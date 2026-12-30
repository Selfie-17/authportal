package com.selva.authportal.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.selva.authportal.dto.*;
import com.selva.authportal.exception.ConflictException;
import com.selva.authportal.exception.ResourceNotFoundException;
import com.selva.authportal.model.FileType;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.StudentEvaluation;
import com.selva.authportal.model.Submission;
import com.selva.authportal.model.SubmissionFile;
import com.selva.authportal.model.TeacherFeedback;
import com.selva.authportal.model.User;
import com.selva.authportal.model.YearLevel;
import com.selva.authportal.repository.StudentEvaluationRepository;
import com.selva.authportal.repository.TeacherFeedbackRepository;
import com.selva.authportal.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.InputStreamResource;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Service managing Teacher Evaluations and Human Teacher Feedback.
 *
 * Key guarantees:
 * - Multi-provider support: Gemini and Ollama evaluations coexist for each student and week.
 * - Dynamic student rows: exactly one row per Student ID.
 * - Dynamic week columns: dynamically generated from uploaded data and sorted naturally.
 * - High performance: lightweight projections avoid loading multi-megabyte raw JSON across DB connections.
 * - Independence rule: Teacher feedback belongs to (student_id + week) and never alters AI evaluation data.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EvaluationService {

    private final StudentEvaluationRepository evaluationRepository;
    private final TeacherFeedbackRepository feedbackRepository;
    private final ObjectMapper objectMapper;
    private final com.selva.authportal.repository.UserRepository userRepository;
    private final com.selva.authportal.repository.SubmissionRepository submissionRepository;
    private final StorageService storageService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate jdbc;
    private final org.springframework.context.ApplicationEventPublisher eventPublisher;

    @Autowired(required = false)
    private TransactionTemplate transactionTemplate;

    @Autowired(required = false)
    private TeacherAccessService access;

    @Autowired(required = false)
    private EmailRecipients emailRecipients;

    @Autowired(required = false)
    private AuditService audit;

    @Autowired(required = false)
    private OfficialMarks officialMarks;

    @Autowired(required = false)
    private AiReportList aiReports;

    // Regex for parsing week identifier e.g. "week-01", "week-2", "Week 5", "week_10", "1"
    private static final Pattern WEEK_NUMBER_PATTERN = Pattern.compile("(?i)(?:week[_-]?0*(\\d+)|\\b(\\d+)\\b)");

    // Markdown score extraction patterns (legacy schema fallback)
    private static final Pattern OBJECTIVE_PATTERN = Pattern.compile("(?i)\\|\\s*Objective of the Lab\\s*\\|\\s*([^|\\r\\n]+?)\\s*\\|");
    private static final Pattern PROBLEM_PATTERN = Pattern.compile("(?i)\\|\\s*Problem Understanding\\s*\\|\\s*([^|\\r\\n]+?)\\s*\\|");
    private static final Pattern LOGIC_PATTERN = Pattern.compile("(?i)\\|\\s*Logic\\s*/?\\s*Approach Used\\s*\\|\\s*([^|\\r\\n]+?)\\s*\\|");
    private static final Pattern VARIABLES_PATTERN = Pattern.compile("(?i)\\|\\s*Important Variables(?: and Their Purpose)?\\s*\\|\\s*([^|\\r\\n]+?)\\s*\\|");
    private static final Pattern OBSERVED_PATTERN = Pattern.compile("(?i)\\|\\s*What I Observed\\s*\\|\\s*([^|\\r\\n]+?)\\s*\\|");
    private static final Pattern TOTAL_PATTERN = Pattern.compile("(?i)\\|\\s*\\*\\*Total\\*\\*\\s*\\|\\s*\\*\\*?([^|\\r\\n*]+?)\\*\\*?\\s*\\|");
    private static final Pattern FINAL_SCORE_PATTERN = Pattern.compile("(?i)\\|\\s*\\*\\*Final Score\\*\\*\\s*\\|\\s*\\*\\*?([^|\\r\\n*]+?)\\*\\*?\\s*\\|");
    private static final Pattern ASSESSMENT_PATTERN = Pattern.compile("(?i)### Overall Assessment(?:\\r?\\n|\\\\n|\\s)+([^#\\r\\n]+)");

    /**
     * Helper record holding normalized week representation.
     */
    public record WeekInfo(String displayName, int weekNumber) {}

    /**
     * Normalizes arbitrary week strings to "Week X" and integer number for sorting.
     */
    public static WeekInfo normalizeWeek(String rawWeek) {
        if (rawWeek == null || rawWeek.trim().isEmpty()) {
            return new WeekInfo("Week 1", 1);
        }
        String trimmed = rawWeek.trim();
        Matcher matcher = WEEK_NUMBER_PATTERN.matcher(trimmed);
        if (matcher.find()) {
            String numStr = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
            try {
                int num = Integer.parseInt(numStr);
                return new WeekInfo("Week " + num, num);
            } catch (NumberFormatException ignored) {}
        }
        return new WeekInfo(trimmed, 999);
    }

    /** Imports an evaluation file. Nothing is saved unless every entry is valid. */
    @Transactional(isolation = Isolation.READ_COMMITTED) // sees marks that were saved while it waited
    public EvaluationUploadResponse processJsonUpload(MultipartFile file, String provider, Integer semester,
                                                      Integer sessionYear, Long courseId) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Uploaded JSON file is empty.");
        }
        return processJsonString(new String(file.getBytes(), StandardCharsets.UTF_8), provider, semester, sessionYear, courseId);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED) // sees marks that were saved while it waited
    public EvaluationUploadResponse processJsonString(String jsonContent) throws IOException {
        return processJsonString(jsonContent, null, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED) // sees marks that were saved while it waited
    public EvaluationUploadResponse processJsonString(String jsonContent, String forcedProvider) throws IOException {
        return processJsonString(jsonContent, forcedProvider, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED) // sees marks that were saved while it waited
    public EvaluationUploadResponse processJsonString(String jsonContent, String forcedProvider, Integer semester) throws IOException {
        return processJsonString(jsonContent, forcedProvider, semester != null ? semester : AcademicScope.currentSemester(), null, null);
    }

    private record StudentEvaluationInput(String studentId, JsonNode node) {}

    private record StudentCohort(String branch, String year, String section) {}

    /**
     * Imports evaluation JSON for one term. Subject, session and semester come from the request or the file.
     * Supports both Schema 2.0 (Gemini, Ollama object dictionaries) and Schema 1.0 (arrays).
     */
    @Transactional(isolation = Isolation.READ_COMMITTED) // sees marks that were saved while it waited
    public EvaluationUploadResponse processJsonString(String jsonContent, String forcedProvider, Integer semester,
                                                      Integer sessionYear, Long courseId) throws IOException {
        JsonNode root;
        try {
            root = objectMapper.readTree(jsonContent);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalArgumentException("The file is not valid JSON.");
        }
        if (root == null) throw new IllegalArgumentException("Uploaded JSON file is empty.");
        List<StudentEvaluationInput> studentInputs = new ArrayList<>();
        String rootWeek = null;
        String rootSection = null;
        String rootProvider = (forcedProvider != null && !forcedProvider.trim().isEmpty())
                ? forcedProvider.trim().toLowerCase()
                : null;

        if (root.isObject()) {
            if (root.hasNonNull("week_id")) rootWeek = root.get("week_id").asText();
            else if (root.hasNonNull("week")) rootWeek = root.get("week").asText();

            if (root.hasNonNull("section_id")) rootSection = root.get("section_id").asText();
            else if (root.hasNonNull("section")) rootSection = root.get("section").asText();

            if (rootProvider == null && root.hasNonNull("provider")) {
                rootProvider = root.get("provider").asText().trim().toLowerCase();
            }

            if (root.has("students")) {
                JsonNode studentsNode = root.get("students");
                if (studentsNode.isObject()) {
                    // Schema 2.0: Map of student_id -> student evaluation node
                    Iterator<Map.Entry<String, JsonNode>> fields = studentsNode.fields();
                    while (fields.hasNext()) {
                        Map.Entry<String, JsonNode> entry = fields.next();
                        studentInputs.add(new StudentEvaluationInput(entry.getKey(), entry.getValue()));
                    }
                } else if (studentsNode.isArray()) {
                    // Legacy Schema 1.0: Array of student objects
                    for (JsonNode sNode : studentsNode) {
                        String sId = sNode.hasNonNull("student_id") ? sNode.get("student_id").asText() : null;
                        studentInputs.add(new StudentEvaluationInput(sId, sNode));
                    }
                }
            } else if (root.has("student_id")) {
                studentInputs.add(new StudentEvaluationInput(root.get("student_id").asText(), root));
            }
        } else if (root.isArray()) {
            for (JsonNode sNode : root) {
                String sId = sNode.hasNonNull("student_id") ? sNode.get("student_id").asText() : null;
                studentInputs.add(new StudentEvaluationInput(sId, sNode));
            }
        }

        if (studentInputs.isEmpty()) {
            throw new IllegalArgumentException("No student evaluations found in the provided JSON.");
        }

        List<String> problems = new ArrayList<>();
        Map<String, StudentEvaluation> incoming = new LinkedHashMap<>();
        Map<String, Set<Long>> subjects = new HashMap<>();
        Integer usedSemester = null;
        Integer usedSession = null;
        int position = 0;

        for (StudentEvaluationInput input : studentInputs) {
            position++;
            JsonNode sNode = input.node();
            String studentId = input.studentId() == null ? "" : input.studentId().trim().toUpperCase(Locale.ROOT);
            String label = studentId.isEmpty() ? "Entry " + position : studentId;
            try {
                if (!studentId.matches("[A-Z]\\d{6}")) throw new IllegalArgumentException("the student ID is missing or invalid");
                if (sNode == null || !sNode.isObject()) throw new IllegalArgumentException("there is no evaluation");

                String provider = rootProvider != null ? rootProvider
                        : sNode.hasNonNull("provider") ? sNode.get("provider").asText().trim().toLowerCase(Locale.ROOT) : "gemini";
                if (!provider.matches("[a-z0-9._-]{1,32}")) throw new IllegalArgumentException("the AI provider name is invalid");

                String rawWeek = text(sNode, "week_id", "week");
                WeekInfo week = normalizeWeek(rawWeek != null ? rawWeek : rootWeek);
                if ((rawWeek == null && rootWeek == null) || week.weekNumber() < 1 || week.weekNumber() > 52) {
                    throw new IllegalArgumentException("the week is missing or invalid");
                }

                Integer itemSemester = agreed("semester", semester, sNode, root);
                if (itemSemester == null) throw new IllegalArgumentException("the semester is missing");
                resolveSemester(itemSemester);
                Integer itemSession = agreed("session_year", sessionYear, sNode, root);
                if (itemSession == null) itemSession = AcademicScope.latestSessionYear(itemSemester);
                if (itemSession < 2000 || itemSession > 2100) throw new IllegalArgumentException("the academic year is invalid");
                Integer fileCourse = agreed("course_id", courseId == null ? null : Math.toIntExact(courseId), sNode, root);
                usedSemester = itemSemester;
                usedSession = itemSession;

                Long subject = resolveSubject(studentId, itemSession, itemSemester,
                        fileCourse == null ? null : fileCourse.longValue(), subjects);
                ParsedScores scores = parseScores(sNode);
                requireValidScore(scores.finalScore());

                String section = text(sNode, "section_id", "section");
                StudentEvaluation evaluation = StudentEvaluation.builder()
                        .studentId(studentId).week(week.displayName()).weekNumber(week.weekNumber())
                        .provider(provider).semester(itemSemester).sessionYear(itemSession).courseId(subject)
                        .sectionId(section != null ? section : rootSection)
                        .modelName(text(sNode, "model_name")).grade(text(sNode, "grade")).status(text(sNode, "status"))
                        .objectiveScore(scores.objectiveScore())
                        .problemUnderstandingScore(scores.problemUnderstandingScore())
                        .logicScore(scores.logicScore()).variablesScore(scores.variablesScore())
                        .observationScore(scores.observationScore()).totalScore(scores.totalScore())
                        .finalScore(scores.finalScore()).assessment(scores.assessment()).rawJson(sNode.toString())
                        .build();
                if (incoming.putIfAbsent(identity(evaluation), evaluation) != null) {
                    throw new IllegalArgumentException("the same evaluation appears more than once in the file");
                }
            } catch (IllegalArgumentException | ArithmeticException e) {
                problems.add(label + ": " + e.getMessage());
            }
        }
        if (!problems.isEmpty()) {
            throw new IllegalArgumentException("Nothing was imported. " + problems.size() + " of " + studentInputs.size()
                    + " entries have problems: " + String.join("; ", problems.subList(0, Math.min(5, problems.size())))
                    + (problems.size() > 5 ? "; and more." : "."));
        }
        return saveImport(incoming, rootProvider, usedSemester, usedSession, subjects);
    }

    private EvaluationUploadResponse saveImport(Map<String, StudentEvaluation> incoming, String provider, int semester, int sessionYear,
                                                Map<String, Set<Long>> subjects) {
        Set<String> students = new HashSet<>();
        Set<String> weeks = new LinkedHashSet<>();
        Set<Integer> semesters = new HashSet<>();
        incoming.values().forEach(e -> {
            students.add(e.getStudentId());
            weeks.add(e.getWeek());
            semesters.add(e.getSemester());
        });
        // A teacher who is saving marks or feedback finishes first; the import then sees and keeps them.
        evaluationRepository.lockReports(students, weeks);
        Map<String, StudentEvaluation> existing = new HashMap<>();
        for (Integer term : semesters) {
            evaluationRepository.findByStudentIdInAndWeekInAndSemester(students, weeks, term)
                    // A row with a stored session wins over an older row whose session is only inferred.
                    .forEach(e -> existing.merge(identity(e), e, (a, b) -> a.getSessionYear() != null ? a : b));
        }
        Set<String> reviewed = feedbackRepository.findByStudentIdIn(students).stream().filter(TeacherFeedback::isReviewed)
                .map(fb -> feedbackKey(fb.getStudentId(), fb.getWeek(), fb.getSemester(), fb.effectiveSessionYear(), fb.getCourseId()))
                .collect(Collectors.toSet());

        List<StudentEvaluation> toSave = new ArrayList<>();
        Set<String> kept = new TreeSet<>();
        Set<String> conflicting = new TreeSet<>();
        Map<String, Set<Long>> labs = new HashMap<>();
        if (officialMarks != null) {
            incoming.values().stream().map(e -> List.of(e.getSessionYear(), e.getSemester())).distinct().forEach(term ->
                    officialMarks.labMarks(term.get(0), term.get(1), null, null, null).forEach(m -> labs.computeIfAbsent(
                            feedbackKey(m.studentId(), m.week(), m.semester(), m.sessionYear(), null), k -> new HashSet<>()).add(m.courseId())));
        }
        Set<Long> matched = new HashSet<>();
        for (var entry : incoming.entrySet()) {
            StudentEvaluation next = entry.getValue();
            Set<Long> graded = labs.get(feedbackKey(next.getStudentId(), next.getWeek(), next.getSemester(), next.getSessionYear(), null));
            if (graded != null && graded.contains(certainSubject(next, subjects))) {
                conflicting.add(next.getStudentId());
                continue;
            }
            StudentEvaluation current = existing.get(entry.getKey());
            if (current == null) current = sameWorkOtherSubjectForm(next, existing, subjects);
            if (current != null) {
                if (current.getId() != null && !matched.add(current.getId())) {
                    throw new IllegalArgumentException("Nothing was imported. The same evaluation of " + next.getStudentId()
                            + " appears more than once in the file, with and without a subject.");
                }
                // The stored subject stays, so the report keeps its feedback, emails and address.
                next.setCourseId(current.getCourseId());
            }
            if (current == null) {
                toSave.add(next);
            } else if (current.getScoreEditedAt() != null || reviewed.contains(feedbackKey(next.getStudentId(), next.getWeek(),
                    next.getSemester(), next.getSessionYear(), next.getCourseId()))) {
                kept.add(next.getStudentId());
            } else {
                next.setId(current.getId());
                next.setCreatedAt(current.getCreatedAt());
                toSave.add(next);
            }
        }
        evaluationRepository.saveAll(toSave);
        if (audit != null) {
            audit.done("MARKS_IMPORTED", "EVALUATIONS", null, "session " + sessionYear + ", semester " + semester + ", "
                    + String.join(", ", weeks) + ": " + toSave.size() + " saved, " + (incoming.size() - toSave.size()) + " not changed, "
                    + conflicting.size() + " students with lab marks");
        }
        log.info("Imported evaluations saved={} kept={} semester={} sessionYear={} weeks={}",
                toSave.size(), incoming.size() - toSave.size(), semester, sessionYear, weeks);

        return EvaluationUploadResponse.builder()
                .success(true)
                .message("Successfully processed " + toSave.size() + " " + (provider != null ? provider.toUpperCase(Locale.ROOT) : "AI")
                        + " evaluations (Semester " + semester + ")."
                        + (kept.isEmpty() ? "" : " Kept the marks of " + kept.size()
                        + " student(s) unchanged because a teacher already reviewed or changed them.")
                        + (conflicting.isEmpty() ? "" : " Left out " + conflicting.size() + " student(s) because their lab submission"
                        + " already has marks for this subject and week: " + String.join(", ", conflicting.stream().limit(5).toList())
                        + (conflicting.size() > 5 ? " and more." : ".")))
                .processedCount(toSave.size())
                .semester(semester)
                .sessionYear(sessionYear)
                .weeks(new ArrayList<>(weeks))
                .keptStudents(new ArrayList<>(kept))
                .conflictingStudents(new ArrayList<>(conflicting))
                .build();
    }

    /**
     * The stored record of the same report when only one of the two names the subject. That is certain only for
     * a student with a single subject that term.
     */
    private StudentEvaluation sameWorkOtherSubjectForm(StudentEvaluation next, Map<String, StudentEvaluation> existing,
                                                       Map<String, Set<Long>> cache) {
        Set<Long> taken = subjectsOf(next.getStudentId(), next.getSessionYear(), next.getSemester(), cache);
        if (taken.size() != 1) return null;
        Long only = taken.iterator().next();
        if (next.getCourseId() == null) return existing.get(identity(next, only));
        return only.equals(next.getCourseId()) ? existing.get(identity(next, null)) : null;
    }

    /** The named subject, or the only one the student has that term. */
    private Long certainSubject(StudentEvaluation e, Map<String, Set<Long>> cache) {
        if (e.getCourseId() != null) return e.getCourseId();
        Set<Long> taken = subjectsOf(e.getStudentId(), e.getSessionYear(), e.getSemester(), cache);
        return taken.size() == 1 ? taken.iterator().next() : null;
    }

    private static String identity(StudentEvaluation e) {
        return identity(e, e.getCourseId());
    }

    private static String identity(StudentEvaluation e, Long courseId) {
        return feedbackKey(e.getStudentId(), e.getWeek(), e.getSemester(), e.effectiveSessionYear(), courseId)
                + "::" + (e.getProvider() == null ? "" : e.getProvider().toLowerCase(Locale.ROOT));
    }

    private static String feedbackKey(String studentId, String week, Integer semester, int sessionYear, Long courseId) {
        return studentId.trim().toUpperCase(Locale.ROOT) + "::" + week + "::" + semester + "::" + sessionYear + "::" + courseId;
    }

    private static String text(JsonNode node, String... names) {
        for (String name : names) {
            if (node.hasNonNull(name) && !node.get(name).asText().isBlank()) return node.get(name).asText().trim();
        }
        return null;
    }

    /** A value may be chosen on the page or written in the file, but the two must not disagree. */
    private static Integer agreed(String field, Integer chosen, JsonNode item, JsonNode root) {
        String written = text(item, field);
        if (written == null && root.isObject()) written = text(root, field);
        if (written == null) return chosen;
        int value;
        try {
            value = Integer.parseInt(written);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(field + " is not a number");
        }
        if (chosen != null && chosen != value) {
            throw new IllegalArgumentException("the file says " + field + " " + value + " but " + chosen + " was chosen");
        }
        return value;
    }

    /** Uses the given subject, or the student's only subject that term. Never guesses between several. */
    private Long resolveSubject(String studentId, int sessionYear, int semester, Long courseId, Map<String, Set<Long>> cache) {
        if (access == null) return courseId;
        if (courseId == null && semester == 1) return null;
        Set<Long> enrolled = subjectsOf(studentId, sessionYear, semester, cache);
        if (courseId != null) {
            if (!enrolled.contains(courseId)) throw new IllegalArgumentException("the student does not take this subject in that term");
            return courseId;
        }
        if (enrolled.size() > 1) {
            throw new IllegalArgumentException("the subject is missing (add course_id; the student has several subjects)");
        }
        return enrolled.isEmpty() ? null : enrolled.iterator().next();
    }

    private Set<Long> subjectsOf(String studentId, int sessionYear, int semester, Map<String, Set<Long>> cache) {
        if (access == null) return Set.of();
        String term = sessionYear + "/" + semester + "/";
        if (!cache.containsKey(term)) {
            cache.put(term, Set.of());
            access.enrolledSubjects(sessionYear, semester, null).forEach((student, courses) -> cache.put(term + student, courses));
        }
        return cache.getOrDefault(term + studentId, Set.of());
    }

    private static void requireValidScore(String finalScore) {
        Matcher m = Pattern.compile("^\\s*(-?\\d+(?:\\.\\d+)?)\\s*(?:/\\s*(\\d+(?:\\.\\d+)?))?").matcher(finalScore == null ? "" : finalScore);
        if (!m.find()) return; // "N/A": evaluated without a mark
        double max = m.group(2) == null ? 10 : Double.parseDouble(m.group(2));
        double score = Double.parseDouble(m.group(1));
        if (score < 0 || score > max) throw new IllegalArgumentException("the final score is outside 0 to " + max);
    }

    /**
     * Extracts scores and overall assessment from evaluation markdown or direct attributes.
     * Supports Schema 2.0 criteria_scores (D1..D5) and Schema 1.0 tables.
     */
    private ParsedScores parseScores(JsonNode sNode) {
        String objective = null;
        String problem = null;
        String logic = null;
        String variables = null;
        String observed = null;
        String total = null;
        String finalScore = null;
        String assessment = null;

        // 1. Schema 2.0: Structured criteria_scores (D1..D5)
        if (sNode.has("criteria_scores") && sNode.get("criteria_scores").isObject()) {
            JsonNode cNode = sNode.get("criteria_scores");
            if (cNode.has("D1")) objective = formatCriteriaScore(cNode.get("D1"));
            if (cNode.has("D2")) problem = formatCriteriaScore(cNode.get("D2"));
            if (cNode.has("D3")) logic = formatCriteriaScore(cNode.get("D3"));
            if (cNode.has("D4")) variables = formatCriteriaScore(cNode.get("D4"));
            if (cNode.has("D5")) observed = formatCriteriaScore(cNode.get("D5"));
        }

        // Schema 2.0 direct score fields
        if (sNode.hasNonNull("score_display")) {
            finalScore = sanitize(sNode.get("score_display").asText());
            total = finalScore;
        } else if (sNode.hasNonNull("recommended_score")) {
            double sc = sNode.get("recommended_score").asDouble();
            double max = sNode.hasNonNull("max_score") ? sNode.get("max_score").asDouble() : 10.0;
            finalScore = sc + " / " + max;
            total = finalScore;
        }

        // 2. Schema 1.0 or legacy markdown inspection
        String evalMarkdown = "";
        if (sNode.hasNonNull("full_report_markdown")) {
            evalMarkdown = sNode.get("full_report_markdown").asText();
        } else if (sNode.hasNonNull("evaluation")) {
            evalMarkdown = sNode.get("evaluation").asText();
        }

        if (!evalMarkdown.isEmpty()) {
            String evalBlock = evalMarkdown;
            int overallEvalIdx = evalMarkdown.indexOf("### Overall Evaluation");
            if (overallEvalIdx != -1) {
                evalBlock = evalMarkdown.substring(overallEvalIdx);
            } else {
                int finalScoreIdx = evalMarkdown.indexOf("## 📊 Final Score");
                if (finalScoreIdx != -1) {
                    evalBlock = evalMarkdown.substring(finalScoreIdx);
                }
            }

            if (objective == null) objective = extractRegex(OBJECTIVE_PATTERN, evalBlock);
            if (problem == null) problem = extractRegex(PROBLEM_PATTERN, evalBlock);
            if (logic == null) logic = extractRegex(LOGIC_PATTERN, evalBlock);
            if (variables == null) variables = extractRegex(VARIABLES_PATTERN, evalBlock);
            if (observed == null) observed = extractRegex(OBSERVED_PATTERN, evalBlock);
            if (total == null) total = extractRegex(TOTAL_PATTERN, evalBlock);
            if (finalScore == null) finalScore = extractRegex(FINAL_SCORE_PATTERN, evalBlock);
            assessment = extractRegex(ASSESSMENT_PATTERN, evalMarkdown);
        }

        // 3. Fallback direct attributes
        if (objective == null && sNode.hasNonNull("objective_score")) objective = sanitize(sNode.get("objective_score").asText());
        if (problem == null && sNode.hasNonNull("problem_understanding_score")) problem = sanitize(sNode.get("problem_understanding_score").asText());
        if (logic == null && sNode.hasNonNull("logic_score")) logic = sanitize(sNode.get("logic_score").asText());
        if (variables == null && sNode.hasNonNull("variables_score")) variables = sanitize(sNode.get("variables_score").asText());
        if (observed == null && sNode.hasNonNull("observation_score")) observed = sanitize(sNode.get("observation_score").asText());
        if (total == null && sNode.hasNonNull("total_score")) total = sanitize(sNode.get("total_score").asText());
        if (finalScore == null && sNode.hasNonNull("final_score")) finalScore = sanitize(sNode.get("final_score").asText());
        if (assessment == null && sNode.hasNonNull("assessment")) assessment = sNode.get("assessment").asText();

        // 4. Fallback status or grade as assessment if missing
        if (assessment == null) {
            if (sNode.hasNonNull("status")) assessment = "Status: " + sNode.get("status").asText();
            else if (sNode.hasNonNull("grade")) assessment = "Grade: " + sNode.get("grade").asText();
            else assessment = "No assessment provided.";
        }
        if (finalScore == null) finalScore = "N/A";
        if (total == null) total = finalScore;

        return new ParsedScores(objective, problem, logic, variables, observed, total, finalScore, assessment);
    }

    private String formatCriteriaScore(JsonNode dNode) {
        if (dNode == null) return null;
        if (dNode.hasNonNull("score") && dNode.hasNonNull("max_score")) {
            return dNode.get("score").asText() + " / " + dNode.get("max_score").asText();
        } else if (dNode.hasNonNull("score")) {
            return dNode.get("score").asText() + " / 2.0";
        }
        return null;
    }

    private String sanitize(String val) {
        if (val == null) return null;
        val = val.trim();
        return val.length() > 250 ? val.substring(0, 250) : val;
    }

    private String extractRegex(Pattern pattern, String text) {
        if (text == null) return null;
        Matcher m = pattern.matcher(text);
        if (m.find()) {
            String val = m.group(1).trim();
            val = val.replace("**", "").trim();
            if (val.length() > 250) {
                val = val.substring(0, 250);
            }
            return val;
        }
        return null;
    }

    private record ParsedScores(
            String objectiveScore,
            String problemUnderstandingScore,
            String logicScore,
            String variablesScore,
            String observationScore,
            String totalScore,
            String finalScore,
            String assessment
    ) {}

    /**
     * Builds the complete teacher evaluation grid response.
     * High-performance implementation:
     * - Uses findAllSummaries() projection to avoid loading multi-megabyte raw JSON across the network.
     * - Eliminates N+1 queries by pre-loading student names strictly from UserRepository.
     * - Supports multi-provider metrics (Gemini, Ollama) per week cell.
     */
    @Transactional(readOnly = true)
    public TeacherEvaluationGridResponse getEvaluationGrid() {
        return getEvaluationGrid(null, null);
    }

    /**
     * Builds the semester-scoped teacher evaluation grid response with real DB cohort metadata.
     */
    @Transactional(readOnly = true)
    public TeacherEvaluationGridResponse getEvaluationGrid(Integer requestedSemester) {
        return getEvaluationGrid(requestedSemester, null);
    }

    /**
     * Builds the semester-scoped teacher evaluation grid response.
     * Teachers get only the students of the classes assigned to them now. Administrators get everyone.
     */
    @Transactional(readOnly = true)
    public TeacherEvaluationGridResponse getEvaluationGrid(Integer requestedSemester, User actor) {
        return getEvaluationGrid(requestedSemester, null, actor);
    }

    /**
     * Builds the session- and semester-scoped teacher evaluation grid response.
     * Teachers get only the students of the classes assigned to them in that session and semester, read anew each time.
     * Administrators get every enrolled student, everyone with a record, and students who are in no class yet.
     */
    @Transactional(readOnly = true)
    public TeacherEvaluationGridResponse getEvaluationGrid(Integer requestedSemester, Integer requestedSessionYear, User actor) {
        return getEvaluationGrid(requestedSemester, requestedSessionYear, null, actor);
    }

    @Transactional(readOnly = true)
    public TeacherEvaluationGridResponse getEvaluationGrid(Integer requestedSemester, Integer requestedSessionYear, Long requestedCourseId, User actor) {
        int currentSem = AcademicScope.currentSemester();
        int currentSessionYear = AcademicScope.currentSessionYear();
        boolean isTeacher = actor != null && actor.getRole() == Role.TEACHER;
        boolean isAdmin = actor != null && actor.getRole() == Role.ADMIN;
        List<Integer> distinctSemesters = evaluationRepository.findDistinctSemesters();
        List<Integer> assignedSemesters = isTeacher ? findAssignedSemesters(actor.getId()) : List.of();
        List<Integer> assignedSessionYears = isTeacher ? findAssignedSessionYears(actor.getId()) : List.of();

        final int selectedSessionYear;
        if (requestedSessionYear != null) {
            if (requestedSessionYear < 2000 || requestedSessionYear > 2100) {
                throw new IllegalArgumentException("Invalid academic session year: " + requestedSessionYear);
            }
            selectedSessionYear = requestedSessionYear;
        } else if (isTeacher && !assignedSessionYears.isEmpty()) {
            selectedSessionYear = assignedSessionYears.contains(currentSessionYear)
                    ? currentSessionYear
                    : assignedSessionYears.get(assignedSessionYears.size() - 1);
        } else {
            selectedSessionYear = currentSessionYear;
        }

        int selectedSem;
        if (requestedSemester != null) {
            selectedSem = resolveSemester(requestedSemester);
        } else if (isTeacher) {
            // The teacher's own classes decide, not the terms that have records.
            List<Integer> own = findAssignedSemesters(actor.getId(), selectedSessionYear);
            selectedSem = own.isEmpty() || own.contains(currentSem) ? currentSem : own.getLast();
        } else if (distinctSemesters.contains(currentSem) || (isAdmin && hasEnrollments(selectedSessionYear, currentSem))) {
            selectedSem = currentSem;
        } else if (!distinctSemesters.isEmpty()) {
            selectedSem = distinctSemesters.get(distinctSemesters.size() - 1);
        } else {
            selectedSem = currentSem;
        }

        TreeSet<Integer> semesterOptions = new TreeSet<>(List.of(1, 2));
        if (distinctSemesters != null) {
            distinctSemesters.stream().filter(Objects::nonNull).forEach(semesterOptions::add);
        }
        assignedSemesters.stream().filter(Objects::nonNull).forEach(semesterOptions::add);
        semesterOptions.add(selectedSem);

        TreeSet<Integer> sessionYearOptions = new TreeSet<>();
        sessionYearOptions.add(currentSessionYear);
        sessionYearOptions.add(selectedSessionYear);
        assignedSessionYears.stream().filter(Objects::nonNull).forEach(sessionYearOptions::add);
        findSessionYears().stream().filter(Objects::nonNull).forEach(sessionYearOptions::add);

        boolean teacherScoped = isTeacher;
        List<TeacherEvaluationGridResponse.SubjectOption> availableSubjects =
                findAvailableSubjects(actor, selectedSessionYear, selectedSem);
        final Long selectedCourseId = requestedCourseId;
        if (selectedCourseId != null) {
            if (isTeacher) {
                assertTeacherCanAccessCourse(actor.getId(), selectedCourseId, selectedSessionYear, selectedSem);
            }
        }

        int assignedClassCount = 0;
        List<AssignedStudent> assignedStudents = List.of();
        Set<String> allowedStudentIds = Set.of();

        if (teacherScoped) {
            assignedClassCount = findAssignedSectionCount(actor.getId(), selectedSessionYear, selectedSem);
            assignedStudents = findAssignedStudents(actor.getId(), selectedSessionYear, selectedSem, selectedCourseId);
            allowedStudentIds = assignedStudents.stream()
                    .map(AssignedStudent::studentId)
                    .collect(Collectors.toSet());
        } else if (isAdmin) {
            assignedStudents = selectedCourseId != null
                    ? findEnrolledStudentsByCourse(selectedCourseId, selectedSessionYear, selectedSem)
                    : findAllStudents(selectedSessionYear, selectedSem);
            if (selectedCourseId != null) {
                allowedStudentIds = assignedStudents.stream()
                        .map(AssignedStudent::studentId)
                        .collect(Collectors.toSet());
            }
        }

        boolean limited = teacherScoped || (isAdmin && selectedCourseId != null);
        List<StudentEvaluationRepository.EvaluationSummary> allSummaries = List.of();
        List<TeacherFeedback> allFeedbacks = List.of();
        List<OfficialMarks.LabMark> labMarks = List.of();
        List<AiReportList.AiReport> drafts = List.of();
        if (!limited || !allowedStudentIds.isEmpty()) {
            Map<String, Set<Long>> taught = teacherScoped
                    ? access.students(actor.getId(), selectedSessionYear, selectedSem, null) : null;
            Map<String, Set<Long>> subjects = selectedCourseId != null && access != null
                    ? access.enrolledSubjects(selectedSessionYear, selectedSem, null) : Map.of();
            Set<String> allowed = allowedStudentIds;
            RecordFilter visible = (studentId, session, course) -> {
                if (studentId == null || session != selectedSessionYear) return false;
                if (limited && !allowed.contains(studentId.trim().toUpperCase(Locale.ROOT))) return false;
                if (taught != null && !isTaught(taught, studentId, course)) return false;
                return selectedCourseId == null || belongsTo(selectedCourseId, course, subjects.get(studentId.trim()));
            };
            // Stored IDs are trimmed and in capitals. Very long lists are read as a whole, which is faster for them.
            boolean few = limited && allowed.size() <= 1000;
            allSummaries = (few ? evaluationRepository.findGridSummariesOfStudents(selectedSem, allowed)
                    : evaluationRepository.findAllGridSummariesBySemester(selectedSem)).stream()
                    .filter(s -> visible.test(s.getStudentId(), sessionOf(s), s.getCourseId())).toList();
            allFeedbacks = (few ? feedbackRepository.findBySemesterAndStudentIdIn(selectedSem, allowed)
                    : feedbackRepository.findBySemester(selectedSem)).stream()
                    .filter(fb -> visible.test(fb.getStudentId(), fb.effectiveSessionYear(), fb.getCourseId())).toList();
            if (officialMarks != null) {
                labMarks = officialMarks.labMarks(selectedSessionYear, selectedSem, selectedCourseId, null, null).stream()
                        .filter(m -> visible.test(m.studentId(), m.sessionYear(), m.courseId())).toList();
            }
            if (aiReports != null) {
                drafts = aiReports.of(selectedSessionYear, selectedSem, selectedCourseId).stream()
                        .filter(d -> visible.test(d.studentId(), selectedSessionYear, d.courseId())).toList();
            }
        }

        Map<String, TeacherFeedback> feedbackMap = allFeedbacks.stream()
                .collect(Collectors.toMap(
                        fb -> cellKey(fb.getStudentId(), fb.getWeek(), fb.getCourseId()),
                        fb -> fb,
                        (existing, replacement) -> existing.getSessionYear() != null ? existing : replacement
                ));

        // Distinct weeks sorted by weekNumber ASC then week ASC
        List<String> sortedWeeks = Stream.concat(allSummaries.stream()
                        .map(e -> new WeekInfo(e.getWeek(), e.getWeekNumber() != null ? e.getWeekNumber() : 1)),
                        labMarks.stream().map(m -> new WeekInfo(m.week(), m.weekNumber())))
                .distinct()
                .sorted(Comparator.comparingInt(WeekInfo::weekNumber).thenComparing(WeekInfo::displayName))
                .map(WeekInfo::displayName)
                .collect(Collectors.toList());

        // Batch pre-load student user directory + roster + semester enrollments (no N+1)
        Map<String, UserRepository.StudentDirectoryProjection> userMap = new HashMap<>();
        Map<String, StudentCohort> cohortMap = new HashMap<>();
        try {
            List<UserRepository.StudentDirectoryProjection> allStudents = userRepository.findAllStudentDirectory();
            for (UserRepository.StudentDirectoryProjection u : allStudents) {
                if (u.getEmail() != null && u.getEmail().contains("@")) {
                    String local = u.getEmail().split("@")[0].trim().toUpperCase();
                    userMap.put(local, u);
                    mergeCohort(cohortMap, local, u.getBranch(), u.getAcademicYear(), u.getSection(), false);
                }
            }
        } catch (Exception e) {
            log.warn("evaluation_grid users=not_loaded error_type={}", e.getClass().getSimpleName());
        }

        if (jdbc != null) {
            try {
                jdbc.queryForList("""
                        SELECT student_id AS studentId, branch, academic_year AS year, section
                        FROM student_roster
                        """, Map.of()).forEach(r -> mergeCohort(
                        cohortMap,
                        strVal(r.get("studentId")),
                        strVal(r.get("branch")),
                        strVal(r.get("year")),
                        strVal(r.get("section")),
                        true
                ));
                jdbc.queryForList("""
                        SELECT e.student_id AS studentId, s.branch, s.year_level AS year, s.section_name AS section
                        FROM academic_enrollments e
                        JOIN academic_sections s ON s.id = e.section_id
                        WHERE s.semester = :semester AND s.session_year = :sessionYear
                        """, Map.of("semester", selectedSem, "sessionYear", selectedSessionYear)).forEach(r -> mergeCohort(
                        cohortMap,
                        strVal(r.get("studentId")),
                        strVal(r.get("branch")),
                        strVal(r.get("year")),
                        strVal(r.get("section")),
                        true
                ));
            } catch (Exception e) {
                log.warn("evaluation_grid roster=not_loaded error_type={}", e.getClass().getSimpleName());
            }
        }

        // studentId -> week -> subject (0 when none is recorded, shown first) -> AI model -> marks
        Map<String, Map<String, TreeMap<Long, Map<String, StudentEvaluationRepository.EvaluationSummary>>>> studentWeeks = new LinkedHashMap<>();
        for (StudentEvaluationRepository.EvaluationSummary summary : allSummaries) {
            studentWeeks.computeIfAbsent(summary.getStudentId().trim().toUpperCase(Locale.ROOT), k -> new LinkedHashMap<>())
                    .computeIfAbsent(summary.getWeek(), k -> new TreeMap<>())
                    .computeIfAbsent(summary.getCourseId() == null ? 0L : summary.getCourseId(), k -> new LinkedHashMap<>())
                    .merge(summary.getProvider() != null ? summary.getProvider().toLowerCase() : "gemini", summary,
                            (x, y) -> x.getSessionYear() != null ? x : y);
        }
        Map<String, List<OfficialMarks.LabMark>> studentLabs = labMarks.stream().collect(Collectors.groupingBy(OfficialMarks.LabMark::studentId));
        // Students who have only lab marks are listed as well.
        studentLabs.keySet().stream().sorted().forEach(id -> studentWeeks.putIfAbsent(id, Map.of()));
        Map<Long, String> subjectNames = new HashMap<>();
        availableSubjects.forEach(subject -> subjectNames.put(subject.getCourseId(), subject.getLabName()));

        Map<String, TeacherEvaluationRowDTO> rowMap = new LinkedHashMap<>();

        if (teacherScoped || isAdmin) {
            for (AssignedStudent assigned : assignedStudents) {
                String key = assigned.studentId();
                UserRepository.StudentDirectoryProjection matchedUser = userMap.get(key);
                // The roster's name, as on the other pages. Account names are typed by the students themselves.
                String studentName = cleanOrNull(assigned.name()) != null || matchedUser == null
                        ? cleanOrNull(assigned.name())
                        : cleanOrNull(matchedUser.getName());
                String profilePic = matchedUser != null ? matchedUser.getProfilePicture() : null;
                StudentCohort cohort = cohortMap.get(key);

                TeacherEvaluationRowDTO row = TeacherEvaluationRowDTO.builder()
                        .rNo(rowMap.size() + 1)
                        .studentId(key)
                        .studentName(studentName)
                        .profilePicture(profilePic)
                        .branch(cleanOrNull(assigned.branch()) != null ? assigned.branch() : (cohort != null ? cohort.branch() : null))
                        .year(cleanOrNull(assigned.year()) != null ? assigned.year() : (cohort != null ? cohort.year() : null))
                        .section(cleanOrNull(assigned.section()) != null ? assigned.section() : (cohort != null ? cohort.section() : null))
                        .evaluations(new HashMap<>())
                        .build();

                populateRowEvaluations(row, key, selectedSem, studentWeeks.getOrDefault(key, Map.of()), feedbackMap,
                        studentLabs.getOrDefault(key, List.of()), subjectNames);
                rowMap.put(key, row);
            }
        }
        if (!teacherScoped) {
            for (var studentEntry : studentWeeks.entrySet()) {
                String studentId = studentEntry.getKey();
                if (rowMap.containsKey(studentId)) {
                    continue;
                }
                String key = studentId.toUpperCase();
                UserRepository.StudentDirectoryProjection matchedUser = userMap.get(key);
                StudentCohort cohort = cohortMap.get(key);
                String studentName = matchedUser != null ? matchedUser.getName() : null;
                String profilePic = matchedUser != null ? matchedUser.getProfilePicture() : null;

                TeacherEvaluationRowDTO row = rowMap.computeIfAbsent(studentId, k -> TeacherEvaluationRowDTO.builder()
                        .rNo(rowMap.size() + 1)
                        .studentId(studentId)
                        .studentName(studentName)
                        .profilePicture(profilePic)
                        .branch(cohort != null ? cohort.branch() : null)
                        .year(cohort != null ? cohort.year() : null)
                        .section(cohort != null ? cohort.section() : null)
                        .evaluations(new HashMap<>())
                        .build()
                );

                populateRowEvaluations(row, studentId, selectedSem, studentEntry.getValue(), feedbackMap,
                        studentLabs.getOrDefault(studentId, List.of()), subjectNames);
            }
        }

        // Every student with a hand-in is enrolled, so no row is missing for a report.
        for (var draft : drafts) {
            var row = rowMap.get(draft.studentId());
            if (row != null) row.getAiReports().computeIfAbsent(draft.week(), k -> new ArrayList<>()).add(draft);
        }

        Set<String> activeBranches = new TreeSet<>();
        Set<String> activeYears = new TreeSet<>(EvaluationService::compareYears);
        Set<String> activeSections = new HashSet<>(); // sorted at the end, not once for every student
        Map<String, TeacherEvaluationGridResponse.CohortOption> activeCohorts = new LinkedHashMap<>();

        for (TeacherEvaluationRowDTO row : rowMap.values()) {
            String b = cleanOrNull(row.getBranch());
            String y = cleanOrNull(row.getYear());
            String s = cleanOrNull(row.getSection());
            if (b != null) activeBranches.add(b);
            if (y != null) activeYears.add(y);
            if (s != null) activeSections.add(s);
            if (b != null || y != null || s != null) {
                String ck = (b != null ? b : "") + "|" + (y != null ? y : "") + "|" + (s != null ? s : "");
                activeCohorts.putIfAbsent(ck, TeacherEvaluationGridResponse.CohortOption.builder()
                        .branch(b)
                        .year(y)
                        .section(s)
                        .build());
            }
        }

        List<TeacherEvaluationGridResponse.CohortOption> sortedCohorts = activeCohorts.values().stream()
                .sorted(Comparator
                        .comparing((TeacherEvaluationGridResponse.CohortOption c) -> c.getBranch() != null ? c.getBranch() : "")
                        .thenComparing(c -> c.getYear() != null ? c.getYear() : "", EvaluationService::compareYears)
                        .thenComparing(c -> c.getSection() != null ? c.getSection() : "", EvaluationService::compareSections))
                .toList();

        return TeacherEvaluationGridResponse.builder()
                .weeks(sortedWeeks)
                .rows(new ArrayList<>(rowMap.values()))
                .totalStudents(rowMap.size())
                .selectedSemester(selectedSem)
                .currentSemester(currentSem)
                .selectedSessionYear(selectedSessionYear)
                .currentSessionYear(currentSessionYear)
                .teacherScoped(teacherScoped)
                .selectedCourseId(selectedCourseId)
                .assignedClassCount(assignedClassCount)
                .assignedStudentCount(assignedStudents.size())
                .subjects(availableSubjects)
                .semesters(new ArrayList<>(semesterOptions))
                .sessionYears(new ArrayList<>(sessionYearOptions))
                .branches(new ArrayList<>(activeBranches))
                .years(new ArrayList<>(activeYears))
                .sections(activeSections.stream().sorted(EvaluationService::compareSections).toList())
                .cohorts(sortedCohorts)
                .build();
    }

    private void populateRowEvaluations(
            TeacherEvaluationRowDTO row,
            String studentId,
            int selectedSem,
            Map<String, TreeMap<Long, Map<String, StudentEvaluationRepository.EvaluationSummary>>> weeks,
            Map<String, TeacherFeedback> feedbackMap,
            List<OfficialMarks.LabMark> labMarks,
            Map<Long, String> subjectNames
    ) {
        for (OfficialMarks.LabMark mark : labMarks) {
            boolean conflict = weeks.getOrDefault(mark.week(), new TreeMap<>()).keySet().stream()
                    .anyMatch(course -> OfficialMarks.mayBeSameWork(course == 0 ? null : course, mark.courseId()));
            row.getLabMarks().computeIfAbsent(mark.week(), k -> new ArrayList<>()).add(conflict ? mark.inConflict() : mark);
        }
        for (var weekEntry : weeks.entrySet()) for (var provMap : weekEntry.getValue().values()) {
            String week = weekEntry.getKey();
            Long course = provMap.values().iterator().next().getCourseId();
            TeacherFeedback fb = feedbackMap.get(cellKey(studentId, week, course));
            boolean reviewed = (fb != null && fb.isReviewed());
            String feedbackText = (fb != null) ? fb.getFeedbackText() : null;

            Map<String, EvaluationCellDTO.ProviderSummaryDTO> providerSummaries = new HashMap<>();
            List<String> availableProviders = new ArrayList<>(provMap.keySet());
            String geminiScore = null;
            String ollamaScore = null;

            for (Map.Entry<String, StudentEvaluationRepository.EvaluationSummary> pEntry : provMap.entrySet()) {
                String pName = pEntry.getKey();
                StudentEvaluationRepository.EvaluationSummary pSum = pEntry.getValue();

                if ("gemini".equalsIgnoreCase(pName)) {
                    geminiScore = pSum.getFinalScore();
                } else if ("ollama".equalsIgnoreCase(pName)) {
                    ollamaScore = pSum.getFinalScore();
                }

                if (row.getSectionId() == null && pSum.getSectionId() != null) {
                    row.setSectionId(pSum.getSectionId());
                }

                providerSummaries.put(pName, EvaluationCellDTO.ProviderSummaryDTO.builder()
                        .provider(pName)
                        .modelName(pSum.getModelName())
                        .finalScore(pSum.getFinalScore())
                        .totalScore(pSum.getTotalScore())
                        .grade(pSum.getGrade())
                        .status(pSum.getStatus())
                        .objectiveScore(pSum.getObjectiveScore())
                        .problemUnderstandingScore(pSum.getProblemUnderstandingScore())
                        .logicScore(pSum.getLogicScore())
                        .variablesScore(pSum.getVariablesScore())
                        .observationScore(pSum.getObservationScore())
                        .build());
            }

            StudentEvaluationRepository.EvaluationSummary primary = provMap.get("gemini");
            if (primary == null) {
                primary = provMap.get("ollama");
            }
            if (primary == null && !provMap.isEmpty()) {
                primary = provMap.values().iterator().next();
            }

            EvaluationCellDTO cell = EvaluationCellDTO.builder()
                    .studentId(studentId)
                    .week(week)
                    .semester(selectedSem)
                    .sessionYear(primary != null ? sessionOf(primary) : null)
                    .courseId(course)
                    .subject(subjectNames.get(course))
                    .conflict(labMarks.stream().anyMatch(m -> m.week().equals(week) && OfficialMarks.mayBeSameWork(course, m.courseId())))
                    .objectiveScore(primary != null ? primary.getObjectiveScore() : null)
                    .problemUnderstandingScore(primary != null ? primary.getProblemUnderstandingScore() : null)
                    .logicScore(primary != null ? primary.getLogicScore() : null)
                    .variablesScore(primary != null ? primary.getVariablesScore() : null)
                    .observationScore(primary != null ? primary.getObservationScore() : null)
                    .totalScore(primary != null ? primary.getTotalScore() : null)
                    .finalScore(primary != null ? primary.getFinalScore() : null)
                    .provider(primary != null ? primary.getProvider() : null)
                    .modelName(primary != null ? primary.getModelName() : null)
                    .grade(primary != null ? primary.getGrade() : null)
                    .status(primary != null ? primary.getStatus() : null)
                    .geminiScore(geminiScore)
                    .ollamaScore(ollamaScore)
                    .availableProviders(availableProviders)
                    .providers(providerSummaries)
                    .reviewed(reviewed)
                    .feedbackText(feedbackText)
                    .build();

            if (row.getEvaluations().putIfAbsent(week, cell) != null) {
                row.getMoreEvaluations().computeIfAbsent(week, k -> new ArrayList<>()).add(cell);
            }
        }
    }

    private record AssignedStudent(String studentId, String name, String branch, String year, String section) {}

    private List<Integer> findAssignedSemesters(Long teacherId) {
        if (jdbc == null || teacherId == null) return List.of();
        try {
            return jdbc.queryForList("""
                    SELECT DISTINCT s.semester
                    FROM academic_lab_faculty f
                    JOIN academic_labs l ON l.id = f.lab_id
                    JOIN academic_sections s ON s.id = l.section_id
                    WHERE f.faculty_id = :teacherId
                    ORDER BY s.semester ASC
                    """, Map.of("teacherId", teacherId), Integer.class);
        } catch (Exception e) {
            log.warn("assigned_semesters result=not_loaded teacher_id={} error_type={}", teacherId, e.getClass().getSimpleName());
            return List.of();
        }
    }

    private List<Integer> findAssignedSemesters(Long teacherId, int sessionYear) {
        if (jdbc == null || teacherId == null) return List.of();
        return jdbc.queryForList("""
                SELECT DISTINCT s.semester
                FROM academic_lab_faculty f
                JOIN academic_labs l ON l.id = f.lab_id
                JOIN academic_sections s ON s.id = l.section_id
                WHERE f.faculty_id = :teacherId AND s.session_year = :sessionYear
                ORDER BY s.semester ASC
                """, Map.of("teacherId", teacherId, "sessionYear", sessionYear), Integer.class);
    }

    private boolean hasEnrollments(int sessionYear, int semester) {
        return jdbc != null && Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM academic_enrollments WHERE session_year = :sessionYear AND semester = :semester)
                """, Map.of("sessionYear", sessionYear, "semester", semester), Boolean.class));
    }

    private List<Integer> findAssignedSessionYears(Long teacherId) {
        if (jdbc == null || teacherId == null) return List.of();
        try {
            return jdbc.queryForList("""
                    SELECT DISTINCT s.session_year
                    FROM academic_lab_faculty f
                    JOIN academic_labs l ON l.id = f.lab_id
                    JOIN academic_sections s ON s.id = l.section_id
                    WHERE f.faculty_id = :teacherId
                    ORDER BY s.session_year ASC
                    """, Map.of("teacherId", teacherId), Integer.class);
        } catch (Exception e) {
            log.warn("assigned_sessions result=not_loaded teacher_id={} error_type={}", teacherId, e.getClass().getSimpleName());
            return List.of();
        }
    }

    private List<Integer> findSessionYears() {
        if (jdbc == null) return List.of();
        return jdbc.queryForList("""
                SELECT session_year FROM academic_sections
                UNION SELECT session_year FROM student_evaluations WHERE session_year IS NOT NULL
                UNION SELECT DISTINCT YEAR(created_at + INTERVAL 330 MINUTE) - IF(MONTH(created_at + INTERVAL 330 MINUTE) < 6, 1, 0)
                FROM student_evaluations WHERE session_year IS NULL
                """, Map.of(), Integer.class);
    }

    private int findAssignedSectionCount(Long teacherId, int sessionYear, int semester) {
        if (jdbc == null || teacherId == null) return 0;
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(DISTINCT s.id)
                FROM academic_lab_faculty f
                JOIN academic_labs l ON l.id = f.lab_id
                JOIN academic_sections s ON s.id = l.section_id
                WHERE f.faculty_id = :teacherId
                  AND s.session_year = :sessionYear
                  AND s.semester = :semester
                """, Map.of("teacherId", teacherId, "sessionYear", sessionYear, "semester", semester), Integer.class);
        return count != null ? count : 0;
    }

    private List<AssignedStudent> findAssignedStudents(Long teacherId, int sessionYear, int semester) {
        return findAssignedStudents(teacherId, sessionYear, semester, null);
    }

    private List<AssignedStudent> findAssignedStudents(Long teacherId, int sessionYear, int semester, Long courseId) {
        if (jdbc == null || teacherId == null) return List.of();
        Map<String, Object> params = new HashMap<>();
        params.put("teacherId", teacherId);
        params.put("sessionYear", sessionYear);
        params.put("semester", semester);
        String courseFilter = "";
        if (courseId != null) {
            courseFilter = " AND l.course_id = :courseId ";
            params.put("courseId", courseId);
        }
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT DISTINCT
                       UPPER(e.student_id) AS studentId,
                       r.name AS rosterName,
                       s.branch,
                       s.year_level AS year,
                       s.section_name AS section
                FROM academic_lab_faculty f
                JOIN academic_labs l ON l.id = f.lab_id
                JOIN academic_sections s ON s.id = l.section_id
                JOIN academic_enrollments e ON e.section_id = s.id AND e.session_year = s.session_year AND e.semester = s.semester
                LEFT JOIN student_roster r ON UPPER(r.student_id) = UPPER(e.student_id)
                WHERE f.faculty_id = :teacherId
                  AND s.session_year = :sessionYear
                  AND s.semester = :semester
                """ + courseFilter + """
                ORDER BY s.branch, s.year_level, s.section_name, studentId
                """, params);
        return deduplicateStudents(rows);
    }

    private List<AssignedStudent> findEnrolledStudentsByCourse(Long courseId, int sessionYear, int semester) {
        if (jdbc == null || courseId == null) return List.of();
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT DISTINCT
                       UPPER(e.student_id) AS studentId,
                       r.name AS rosterName,
                       s.branch,
                       s.year_level AS year,
                       s.section_name AS section
                FROM academic_labs l
                JOIN academic_sections s ON s.id = l.section_id
                JOIN academic_enrollments e ON e.section_id = s.id AND e.session_year = s.session_year AND e.semester = s.semester
                LEFT JOIN student_roster r ON UPPER(r.student_id) = UPPER(e.student_id)
                WHERE l.course_id = :courseId
                  AND s.session_year = :sessionYear
                  AND s.semester = :semester
                ORDER BY s.branch, s.year_level, s.section_name, studentId
                """, Map.of("courseId", courseId, "sessionYear", sessionYear, "semester", semester));
        return deduplicateStudents(rows);
    }

    private List<TeacherEvaluationGridResponse.SubjectOption> findAvailableSubjects(User actor, int sessionYear, int semester) {
        if (jdbc == null) return List.of();
        boolean isTeacher = actor != null && actor.getRole() == Role.TEACHER;
        Map<String, Object> params = new HashMap<>();
        params.put("sessionYear", sessionYear);
        params.put("semester", semester);
        String sql;
        if (isTeacher) {
            params.put("teacherId", actor.getId());
            sql = """
                    SELECT DISTINCT
                           c.id AS courseId,
                           c.lab_name AS labName,
                           c.branch AS courseBranch,
                           c.semester AS semester,
                           c.session_year AS sessionYear,
                           s.branch AS secBranch,
                           s.year_level AS secYear,
                           s.section_name AS secName
                    FROM academic_lab_faculty f
                    JOIN academic_labs l ON l.id = f.lab_id
                    JOIN academic_lab_courses c ON c.id = l.course_id
                    JOIN academic_sections s ON s.id = l.section_id
                    WHERE f.faculty_id = :teacherId
                      AND c.session_year = :sessionYear
                      AND c.semester = :semester
                    ORDER BY c.lab_name, c.branch, s.branch, s.year_level, s.section_name
                    """;
        } else {
            sql = """
                    SELECT DISTINCT
                           c.id AS courseId,
                           c.lab_name AS labName,
                           c.branch AS courseBranch,
                           c.semester AS semester,
                           c.session_year AS sessionYear,
                           s.branch AS secBranch,
                           s.year_level AS secYear,
                           s.section_name AS secName
                    FROM academic_lab_courses c
                    LEFT JOIN academic_labs l ON l.course_id = c.id
                    LEFT JOIN academic_sections s ON s.id = l.section_id
                    WHERE c.session_year = :sessionYear
                      AND c.semester = :semester
                    ORDER BY c.lab_name, c.branch, s.branch, s.year_level, s.section_name
                    """;
        }
        List<Map<String, Object>> rows = jdbc.queryForList(sql, params);
        Map<Long, TeacherEvaluationGridResponse.SubjectOption> grouped = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            Long courseId = r.get("courseId") instanceof Number n ? n.longValue() : null;
            if (courseId == null) continue;
            TeacherEvaluationGridResponse.SubjectOption opt = grouped.computeIfAbsent(courseId, id ->
                    TeacherEvaluationGridResponse.SubjectOption.builder()
                            .courseId(id)
                            .labName(cleanOrNull(strVal(r.get("labName"))))
                            .branch(cleanOrNull(strVal(r.get("courseBranch"))))
                            .semester(r.get("semester") instanceof Number n ? n.intValue() : semester)
                            .sessionYear(r.get("sessionYear") instanceof Number n ? n.intValue() : sessionYear)
                            .cohorts(new ArrayList<>())
                            .build()
            );
            String sb = cleanOrNull(strVal(r.get("secBranch")));
            String sy = cleanOrNull(strVal(r.get("secYear")));
            String sn = cleanOrNull(strVal(r.get("secName")));
            if (sb != null || sy != null || sn != null) {
                opt.getCohorts().add(TeacherEvaluationGridResponse.CohortOption.builder()
                        .branch(sb)
                        .year(sy)
                        .section(sn)
                        .build());
            }
        }
        return new ArrayList<>(grouped.values());
    }

    private void assertTeacherCanAccessCourse(Long teacherId, Long courseId, int sessionYear, int semester) {
        if (jdbc == null || teacherId == null || courseId == null) {
            throw new AccessDeniedException("You are not assigned to this subject/lab for the selected term.");
        }
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(1)
                FROM academic_lab_faculty f
                JOIN academic_labs l ON l.id = f.lab_id
                JOIN academic_sections s ON s.id = l.section_id
                WHERE f.faculty_id = :teacherId
                  AND l.course_id = :courseId
                  AND s.session_year = :sessionYear
                  AND s.semester = :semester
                """, Map.of(
                "teacherId", teacherId,
                "courseId", courseId,
                "sessionYear", sessionYear,
                "semester", semester
        ), Integer.class);
        if (count == null || count == 0) {
            throw new AccessDeniedException("You are not assigned to this subject/lab for the selected term.");
        }
    }

    /** Everyone enrolled in the term, then the students of the roster who are in no class at all. */
    private List<AssignedStudent> findAllStudents(int sessionYear, int semester) {
        if (jdbc == null) return List.of();
        List<Map<String, Object>> rows = new ArrayList<>(jdbc.queryForList("""
                SELECT DISTINCT
                       UPPER(e.student_id) AS studentId,
                       r.name AS rosterName,
                       s.branch,
                       s.year_level AS year,
                       s.section_name AS section
                FROM academic_enrollments e
                JOIN academic_sections s ON s.id = e.section_id AND e.session_year = s.session_year AND e.semester = s.semester
                LEFT JOIN student_roster r ON UPPER(r.student_id) = UPPER(e.student_id)
                WHERE s.session_year = :sessionYear
                  AND s.semester = :semester
                ORDER BY s.branch, s.year_level, s.section_name, studentId
                """, Map.of("sessionYear", sessionYear, "semester", semester)));
        rows.addAll(jdbc.queryForList("""
                SELECT UPPER(r.student_id) AS studentId, r.name AS rosterName, r.branch, r.academic_year AS year, r.section
                FROM student_roster r
                WHERE NOT EXISTS (SELECT 1 FROM academic_enrollments e WHERE e.student_id = r.student_id)
                ORDER BY r.branch, r.academic_year, r.section, studentId
                """, Map.of()));
        return deduplicateStudents(rows);
    }

    private List<AssignedStudent> deduplicateStudents(List<Map<String, Object>> rows) {
        Map<String, AssignedStudent> deduplicated = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            String studentId = cleanOrNull(strVal(r.get("studentId")));
            if (studentId == null) continue;
            String normalizedId = studentId.toUpperCase(Locale.ROOT);
            deduplicated.putIfAbsent(normalizedId, new AssignedStudent(
                    normalizedId,
                    cleanOrNull(strVal(r.get("rosterName"))),
                    cleanOrNull(strVal(r.get("branch"))),
                    cleanOrNull(strVal(r.get("year"))),
                    cleanOrNull(strVal(r.get("section")))
            ));
        }
        return new ArrayList<>(deduplicated.values());
    }

    @FunctionalInterface
    private interface RecordFilter {
        boolean test(String studentId, int sessionYear, Long courseId);
    }

    private static int sessionOf(StudentEvaluationRepository.EvaluationSummary s) {
        return s.getSessionYear() != null ? s.getSessionYear() : AcademicScope.sessionYearOf(s.getCreatedAt());
    }

    private static String cellKey(String studentId, String week, Long courseId) {
        return studentId.trim().toUpperCase(Locale.ROOT) + "::" + week + "::" + courseId;
    }

    private static boolean isTaught(Map<String, Set<Long>> taught, String studentId, Long courseId) {
        Set<Long> courses = taught.get(studentId.trim());
        return courses != null && (courseId == null || courses.contains(courseId));
    }

    /** A record without a subject counts for a subject only when it is the student's only one that term. */
    private static boolean belongsTo(Long wanted, Long recordCourse, Set<Long> studentSubjects) {
        return recordCourse != null ? wanted.equals(recordCourse)
                : studentSubjects != null && studentSubjects.size() == 1 && studentSubjects.contains(wanted);
    }

    /**
     * The subjects a teacher may work on for this student, or null when there is no limit (administrators and
     * internal callers). Refuses teachers who do not teach the student, or do not teach the requested subject.
     */
    private Set<Long> allowedCourses(User actor, String studentId, Integer sessionYear, int semester, Long courseId) {
        if (actor == null || !TeacherAccessService.isLimited(actor)) return null;
        Set<Long> courses = access.requireStudent(actor, studentId, sessionYear, semester);
        if (courseId != null && !courses.contains(courseId)) {
            throw new AccessDeniedException("You are not assigned to this subject/lab for the selected term.");
        }
        return courses;
    }

    /** One student's evaluations for one week, one session and one subject. Never mixes subjects or years. */
    private List<StudentEvaluation> findEvaluations(String studentId, String week, int semester, Integer sessionYear,
                                                    Long courseId, User actor) {
        // Most Semester 1 records carry no subject, so there a requested subject narrows the search but is no condition.
        Set<Long> allowed = allowedCourses(actor, studentId, sessionYear, semester, semester == 1 ? null : courseId);
        List<StudentEvaluation> all = evaluationRepository.findAllByStudentIdAndWeekAndSemester(studentId, week, semester)
                .stream().filter(e -> allowed == null || e.getCourseId() == null || allowed.contains(e.getCourseId()))
                .toList();
        int session = sessionYear != null ? sessionYear
                : all.stream().mapToInt(StudentEvaluation::effectiveSessionYear).max().orElse(0);
        all = all.stream().filter(e -> e.effectiveSessionYear() == session).toList();
        if (actor != null && allowed != null && sessionYear == null && !all.isEmpty()) {
            Set<Long> then = access.requireStudent(actor, studentId, session, semester);
            all = all.stream().filter(e -> e.getCourseId() == null || then.contains(e.getCourseId())).toList();
        }
        List<StudentEvaluation> noSubject = all.stream().filter(e -> e.getCourseId() == null).toList();
        if (courseId != null) {
            List<StudentEvaluation> exact = all.stream().filter(e -> courseId.equals(e.getCourseId())).toList();
            if (!exact.isEmpty() || noSubject.isEmpty() || access == null) return exact;
            if (semester == 1) return noSubject;
            return belongsTo(courseId, null, access.enrolledSubjects(session, semester, studentId).get(studentId))
                    ? noSubject : List.of();
        }
        if (!noSubject.isEmpty()) return noSubject;
        if (all.stream().map(StudentEvaluation::getCourseId).distinct().count() > 1) {
            throw new IllegalArgumentException("This student has evaluations for more than one subject in "
                    + week + ". Choose a subject first.");
        }
        return all;
    }

    /** Subjects of one term that marks can be imported for. */
    public List<TeacherEvaluationGridResponse.SubjectOption> subjects(int sessionYear, int semester, User actor) {
        return findAvailableSubjects(actor, sessionYear, resolveSemester(semester));
    }

    /**
     * The report to send for one work: the evaluation report, or the marks of the lab submission. Refused when both
     * systems have marks that may be for the same work, because choosing one is not for the program to decide.
     */
    @Transactional(readOnly = true)
    public SingleStudentReportResponse getOfficialReport(String studentId, String week, String provider, Integer semester,
                                                         Integer sessionYear, Long courseId, User actor) {
        SingleStudentReportResponse report = null;
        ResourceNotFoundException missing = null;
        try {
            report = getStudentReport(studentId, week, provider, semester, sessionYear, courseId, actor);
        } catch (ResourceNotFoundException e) {
            missing = e;
        }
        String id = studentId.trim().toUpperCase(Locale.ROOT);
        WeekInfo weekInfo = normalizeWeek(week);
        int term = report != null ? report.getSemester() : resolveSemester(semester);
        int session = report != null ? report.getSessionYear() : sessionYear != null ? sessionYear : AcademicScope.latestSessionYear(term);
        List<OfficialMarks.LabMark> labs = officialMarks == null ? List.of()
                : officialMarks.labMarks(session, term, null, weekInfo.weekNumber(), id);
        if (report != null) {
            Long course = report.getCourseId();
            if (labs.stream().anyMatch(m -> OfficialMarks.mayBeSameWork(course, m.courseId()))) {
                throw new ConflictException(id + " has marks for " + weekInfo.displayName() + " in an evaluation report and in a lab"
                        + " submission. Compare both on the marks page and delete the evaluation report if it does not apply.");
            }
            return report;
        }
        Set<Long> allowed = labs.isEmpty() ? null : allowedCourses(actor, id, session, term, courseId);
        labs = labs.stream().filter(m -> (courseId == null || courseId.equals(m.courseId()))
                && (allowed == null || allowed.contains(m.courseId()))).toList();
        if (labs.isEmpty()) throw missing;
        if (labs.size() > 1) {
            throw new IllegalArgumentException("This student has marks for more than one subject in " + weekInfo.displayName()
                    + ". Choose a subject first.");
        }
        OfficialMarks.LabMark mark = labs.getFirst();
        return SingleStudentReportResponse.builder().studentId(id).week(mark.week()).semester(term).sessionYear(session)
                .courseId(mark.courseId()).subject(mark.subject()).labMarks(true).finalScore(mark.score()).status("Evaluated")
                .reviewed(true).feedbackText(mark.feedback() == null ? "" : mark.feedback()).build();
    }

    /** The raw records behind one report, chosen exactly as the report itself. */
    @Transactional(readOnly = true)
    public List<StudentEvaluation> reportRecords(SingleStudentReportResponse report) {
        if (report.isLabMarks()) return List.of();
        return findEvaluations(report.getStudentId(), report.getWeek(), report.getSemester(), report.getSessionYear(),
                report.getCourseId(), null);
    }

    private Optional<TeacherFeedback> findFeedback(String studentId, String week, int semester, int sessionYear, Long courseId) {
        return feedbackRepository.findByStudentIdAndWeekAndSemester(studentId, week, semester).stream()
                .filter(fb -> Objects.equals(fb.getCourseId(), courseId) && fb.effectiveSessionYear() == sessionYear)
                .max(Comparator.comparing(fb -> fb.getSessionYear() != null));
    }

    /** The student's own submission for exactly this week, term and subject; null rather than a wrong one. */
    private Submission findSubmission(String studentId, int week, Integer section, int semester, int sessionYear,
                                      Long courseId, User actor) {
        List<Submission> found = submissionRepository
                .findByStudentIdIgnoreCaseAndWeekOrderByVersionDescUpdatedAtDesc(studentId, week).stream()
                .filter(s -> s.effectiveSemester() == semester && s.effectiveSessionYear() == sessionYear).toList();
        if (courseId != null) {
            List<Submission> exact = found.stream().filter(s -> courseId.equals(s.getCourseId())).toList();
            found = !exact.isEmpty() ? exact : semester == 1 || access != null && belongsTo(courseId, null,
                    access.enrolledSubjects(sessionYear, semester, studentId).get(studentId))
                    ? found.stream().filter(s -> s.getCourseId() == null).toList() : List.of();
        } else {
            List<Submission> noSubject = found.stream().filter(s -> s.getCourseId() == null).toList();
            if (!noSubject.isEmpty()) found = noSubject;
            else if (found.stream().map(Submission::getCourseId).distinct().count() > 1) return null;
        }
        if (actor != null) found = found.stream().filter(s -> access.canOpenSubmission(actor, s.getId())).toList();
        List<Submission> candidates = found;
        return found.stream().filter(s -> section == null || section.equals(s.getSection())).findFirst()
                .orElse(candidates.isEmpty() ? null : candidates.get(0));
    }

    private static void mergeCohort(
            Map<String, StudentCohort> cohortMap,
            String studentId,
            String branch,
            String year,
            String section,
            boolean overwriteExisting
    ) {
        String key = cleanOrNull(studentId);
        if (key == null) return;
        key = key.toUpperCase(Locale.ROOT);
        String b = cleanOrNull(branch);
        String y = cleanOrNull(year);
        String s = cleanOrNull(section);
        if (s != null) {
            Integer secNum = parseSectionNumber(s);
            if (secNum != null && (s.toUpperCase(Locale.ROOT).startsWith("SEC") || s.toUpperCase(Locale.ROOT).startsWith("SECTION"))) {
                s = String.valueOf(secNum);
            }
        }
        StudentCohort existing = cohortMap.get(key);
        if (existing == null) {
            if (b != null || y != null || s != null) {
                cohortMap.put(key, new StudentCohort(b, y, s));
            }
        } else {
            String nextB = overwriteExisting && b != null ? b : (existing.branch() != null ? existing.branch() : b);
            String nextY = overwriteExisting && y != null ? y : (existing.year() != null ? existing.year() : y);
            String nextS = overwriteExisting && s != null ? s : (existing.section() != null ? existing.section() : s);
            cohortMap.put(key, new StudentCohort(nextB, nextY, nextS));
        }
    }

    private static String strVal(Object val) {
        return val == null ? null : cleanOrNull(String.valueOf(val));
    }

    private static String cleanOrNull(String val) {
        if (val == null) return null;
        String trimmed = val.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static int compareYears(String a, String b) {
        List<String> order = List.of("E1", "E2", "E3", "E4", "PG1", "PG2");
        int ia = order.indexOf(a != null ? a.toUpperCase(Locale.ROOT) : "");
        int ib = order.indexOf(b != null ? b.toUpperCase(Locale.ROOT) : "");
        if (ia != -1 && ib != -1) return Integer.compare(ia, ib);
        if (ia != -1) return -1;
        if (ib != -1) return 1;
        return String.CASE_INSENSITIVE_ORDER.compare(a != null ? a : "", b != null ? b : "");
    }

    private static int compareSections(String a, String b) {
        Integer na = parseSectionNumber(a);
        Integer nb = parseSectionNumber(b);
        if (na != null && nb != null) return Integer.compare(na, nb);
        return String.CASE_INSENSITIVE_ORDER.compare(a != null ? a : "", b != null ? b : "");
    }

    /**
     * Extracts an integer section number from a raw section identifier (e.g. "SEC2" -> 2, "sec-03" -> 3, "1" -> 1).
     */
    public static Integer parseSectionNumber(String rawSection) {
        if (rawSection == null || rawSection.trim().isEmpty()) {
            return null;
        }
        Matcher matcher = Pattern.compile("(?i)(?:sec[_-]?0*|section[_-]?0*)?(\\d+)").matcher(rawSection.trim());
        if (matcher.find()) {
            try {
                return Integer.parseInt(matcher.group(1));
            } catch (NumberFormatException ignored) {}
        }
        return null;
    }

    /**
     * Scans submission files for the PDF report file, strictly preferring FileType.PDF_REPORT.
     */
    public SubmissionFile findPdfFile(Submission submission) {
        if (submission == null || submission.getFiles() == null || submission.getFiles().isEmpty()) {
            return null;
        }
        for (SubmissionFile file : submission.getFiles()) {
            if (file.getFileType() == FileType.PDF_REPORT) {
                return file;
            }
        }
        for (SubmissionFile file : submission.getFiles()) {
            if (file.getFileExtension() != null && file.getFileExtension().equalsIgnoreCase(".pdf")) {
                return file;
            }
            if (file.getOriginalFilename() != null && file.getOriginalFilename().toLowerCase().endsWith(".pdf")) {
                return file;
            }
        }
        return null;
    }

    public static int resolveSemester(Integer requestedSemester) {
        if (requestedSemester == null) {
            return AcademicScope.currentSemester();
        }
        if (requestedSemester != 1 && requestedSemester != 2) {
            throw new IllegalArgumentException("Semester must be 1 or 2.");
        }
        return requestedSemester;
    }

    private int resolveLookupSemester(String studentId, String week, Integer requestedSemester) {
        if (requestedSemester != null) {
            return resolveSemester(requestedSemester);
        }
        int current = AcademicScope.currentSemester();
        if (!evaluationRepository.findAllByStudentIdAndWeekAndSemester(studentId, week, current).isEmpty()) {
            return current;
        }
        List<StudentEvaluation> existing = evaluationRepository.findAllByStudentIdAndWeek(studentId, week);
        if (!existing.isEmpty() && existing.get(0).getSemester() != null) {
            return existing.get(0).getSemester();
        }
        return current;
    }

    /**
     * Retrieves detailed evaluation report for a single student and week (default provider).
     */
    @Transactional(readOnly = true)
    public SingleStudentReportResponse getStudentReport(String studentId, String week) {
        return getStudentReport(studentId, week, null, null);
    }

    @Transactional(readOnly = true)
    public SingleStudentReportResponse getStudentReport(String studentId, String week, String provider) {
        return getStudentReport(studentId, week, provider, null);
    }

    /**
     * Retrieves detailed evaluation report, OCR text, PDF mapping, and teacher feedback
     * for a single student, week, specific provider (e.g. "gemini" or "ollama"), and semester.
     */
    @Transactional(readOnly = true)
    public SingleStudentReportResponse getStudentReport(String studentId, String week, String provider, Integer semester) {
        return getStudentReport(studentId, week, provider, semester, null);
    }

    /**
     * Retrieves detailed evaluation report, OCR text, PDF mapping, and teacher feedback
     * for a single student, week, specific provider (e.g. "gemini" or "ollama"), and semester.
     */
    @Transactional(readOnly = true)
    public SingleStudentReportResponse getStudentReport(String studentId, String week, String provider, Integer semester, User actor) {
        return getStudentReport(studentId, week, provider, semester, null, actor);
    }

    @Transactional(readOnly = true)
    public SingleStudentReportResponse getStudentReport(String studentId, String week, String provider, Integer semester, Integer sessionYear, User actor) {
        return getStudentReport(studentId, week, provider, semester, sessionYear, null, actor);
    }

    @Transactional(readOnly = true)
    public SingleStudentReportResponse getStudentReport(String studentId, String week, String provider, Integer semester, Integer sessionYear, Long courseId, User actor) {
        String normalizedId = studentId.trim().toUpperCase();
        WeekInfo weekInfo = normalizeWeek(week);
        int targetSemester = resolveLookupSemester(normalizedId, weekInfo.displayName(), semester);
        List<StudentEvaluation> allEvals = findEvaluations(normalizedId, weekInfo.displayName(), targetSemester, sessionYear,
                courseId, actor);
        if (allEvals.isEmpty()) {
            throw new ResourceNotFoundException(
                    "Evaluation not found for student " + normalizedId + " and " + weekInfo.displayName() + " (Semester " + targetSemester + ")"
            );
        }

        List<String> availableProviders = allEvals.stream()
                .map(StudentEvaluation::getProvider)
                .filter(Objects::nonNull)
                .map(String::toLowerCase)
                .distinct()
                .collect(Collectors.toList());

        // Select requested provider or default to Gemini or first available
        StudentEvaluation eval = null;
        if (provider != null && !provider.trim().isEmpty()) {
            String target = provider.trim().toLowerCase();
            eval = allEvals.stream()
                    .filter(e -> e.getProvider() != null && e.getProvider().equalsIgnoreCase(target))
                    .findFirst()
                    .orElse(null);
        }
        if (eval == null) {
            eval = allEvals.stream()
                    .filter(e -> "gemini".equalsIgnoreCase(e.getProvider()))
                    .findFirst()
                    .orElse(allEvals.get(0));
        }

        TeacherFeedback fb = findFeedback(normalizedId, weekInfo.displayName(), targetSemester,
                eval.effectiveSessionYear(), eval.getCourseId()).orElse(null);

        Submission matchingSubmission = findSubmission(normalizedId, eval.getWeekNumber(), parseSectionNumber(eval.getSectionId()),
                targetSemester, eval.effectiveSessionYear(), targetSemester == 2 && courseId != null ? courseId : eval.getCourseId(), actor);
        SubmissionFile pdfFile = findPdfFile(matchingSubmission);

        boolean pdfAvailable = false;
        String pdfFilename = null;
        Long submissionId = null;
        Long submissionFileId = null;

        if (matchingSubmission != null && pdfFile != null) {
            submissionId = matchingSubmission.getId();
            submissionFileId = pdfFile.getId();
            pdfFilename = pdfFile.getOriginalFilename();

            String storageKey = pdfFile.getEffectiveStorageKey();
            // Database-level existence check avoiding slow remote HTTP HEAD roundtrip to Backblaze B2
            if (storageKey != null && !storageKey.trim().isEmpty()) {
                pdfAvailable = true;
            }
        }

        String marksVersion = marksVersion(allEvals);
        String feedbackVersion = feedbackVersion(fb != null && fb.isReviewed(), fb == null ? null : fb.getFeedbackText());

        // 2. Build multi-provider bundled reports map for instant 0ms client-side switching
        Map<String, SingleStudentReportResponse> reportsMap = new LinkedHashMap<>();
        for (StudentEvaluation e : allEvals) {
            SingleStudentReportResponse r = buildSingleReportDto(e, availableProviders, pdfAvailable, pdfFilename, submissionId, submissionFileId, fb);
            String pKey = e.getProvider() != null ? e.getProvider().toLowerCase() : "default";
            r.setMarksVersion(marksVersion);
            r.setFeedbackVersion(feedbackVersion);
            reportsMap.put(pKey, r);
        }

        // 3. Build active report and attach bundled reports map
        SingleStudentReportResponse activeReport = buildSingleReportDto(eval, availableProviders, pdfAvailable, pdfFilename, submissionId, submissionFileId, fb);
        activeReport.setReports(reportsMap);
        activeReport.setMarksVersion(marksVersion);
        activeReport.setFeedbackVersion(feedbackVersion);
        if (emailRecipients != null) activeReport.setStudentEmail(emailRecipients.person(normalizedId).email());

        return activeReport;
    }

    private SingleStudentReportResponse buildSingleReportDto(
            StudentEvaluation eval,
            List<String> availableProviders,
            boolean pdfAvailable,
            String pdfFilename,
            Long submissionId,
            Long submissionFileId,
            TeacherFeedback fb
    ) {
        Map<String, Object> criteriaScoresMap = null;
        List<String> strengthsList = null;
        List<String> recommendationsList = null;
        Map<String, Object> extractionMap = null;
        Map<String, Object> ocrMap = null;
        Map<String, Object> sourceMap = null;
        String rawMarkdown = null;

        if (eval.getRawJson() != null && !eval.getRawJson().isEmpty()) {
            try {
                JsonNode sNode = objectMapper.readTree(eval.getRawJson());
                if (sNode.hasNonNull("full_report_markdown")) {
                    rawMarkdown = sNode.get("full_report_markdown").asText();
                } else if (sNode.hasNonNull("evaluation")) {
                    rawMarkdown = sNode.get("evaluation").asText();
                }

                if (sNode.has("criteria_scores")) {
                    criteriaScoresMap = objectMapper.convertValue(sNode.get("criteria_scores"), new TypeReference<Map<String, Object>>() {});
                }
                if (sNode.has("strengths")) {
                    strengthsList = objectMapper.convertValue(sNode.get("strengths"), new TypeReference<List<String>>() {});
                }
                if (sNode.has("recommendations")) {
                    recommendationsList = objectMapper.convertValue(sNode.get("recommendations"), new TypeReference<List<String>>() {});
                }
                if (sNode.has("extraction")) {
                    extractionMap = objectMapper.convertValue(sNode.get("extraction"), new TypeReference<Map<String, Object>>() {});
                }
                if (sNode.has("ocr")) {
                    ocrMap = objectMapper.convertValue(sNode.get("ocr"), new TypeReference<Map<String, Object>>() {});
                }
                if (sNode.has("source")) {
                    sourceMap = objectMapper.convertValue(sNode.get("source"), new TypeReference<Map<String, Object>>() {});
                }
            } catch (Exception e) {
                log.warn("evaluation_details result=unreadable evaluation_id={} error_type={}", eval.getId(), e.getClass().getSimpleName());
            }
        }

        return SingleStudentReportResponse.builder()
                .studentId(eval.getStudentId())
                .week(eval.getWeek())
                .semester(eval.getSemester())
                .sessionYear(eval.effectiveSessionYear())
                .courseId(eval.getCourseId())
                .sectionId(eval.getSectionId())
                .provider(eval.getProvider())
                .modelName(eval.getModelName())
                .grade(eval.getGrade())
                .status(eval.getStatus())
                .availableProviders(availableProviders)
                .finalScore(eval.getFinalScore())
                .assessment(eval.getAssessment())
                .objectiveScore(eval.getObjectiveScore())
                .problemUnderstandingScore(eval.getProblemUnderstandingScore())
                .logicScore(eval.getLogicScore())
                .variablesScore(eval.getVariablesScore())
                .observationScore(eval.getObservationScore())
                .totalScore(eval.getTotalScore())
                .criteriaScores(criteriaScoresMap)
                .strengths(strengthsList)
                .recommendations(recommendationsList)
                .rawEvaluationMarkdown(rawMarkdown)
                .extraction(extractionMap)
                .ocr(ocrMap)
                .source(sourceMap)
                .pdfAvailable(pdfAvailable)
                .pdfFilename(pdfFilename)
                .submissionId(submissionId)
                .submissionFileId(submissionFileId)
                .reviewed(fb != null && fb.isReviewed())
                .feedbackText(fb != null ? fb.getFeedbackText() : "")
                .build();
    }

    /**
     * Streams the student's uploaded PDF report for inline browser viewing.
     */
    public SubmissionService.DownloadableFile loadStudentPdf(String studentId, String week) {
        return loadStudentPdf(studentId, week, null);
    }

    public SubmissionService.DownloadableFile loadStudentPdf(String studentId, String week, Integer semester) {
        return loadStudentPdf(studentId, week, semester, null);
    }

    public SubmissionService.DownloadableFile loadStudentPdf(String studentId, String week, Integer semester, User actor) {
        return loadStudentPdf(studentId, week, semester, null, actor);
    }

    public SubmissionService.DownloadableFile loadStudentPdf(String studentId, String week, Integer semester, Integer sessionYear, User actor) {
        return loadStudentPdf(studentId, week, semester, sessionYear, null, actor);
    }

    public SubmissionService.DownloadableFile loadStudentPdf(String studentId, String week, Integer semester, Integer sessionYear, Long courseId, User actor) {
        long start = System.nanoTime();
        var file = transactionTemplate == null ? findStudentPdfMetadata(studentId, week, semester, sessionYear, courseId, actor)
                : transactionTemplate.execute(status -> findStudentPdfMetadata(studentId, week, semester, sessionYear, courseId, actor));
        long storageStart = System.nanoTime();
        try {
            InputStream stream = storageService.openStream(file.storageKey());
            return new SubmissionService.DownloadableFile(new InputStreamResource(stream), file.filename(), file.contentType());
        } catch (java.io.FileNotFoundException e) {
            throw new ResourceNotFoundException("PDF file not found in storage with key: " + file.storageKey());
        } catch (IOException e) {
            throw new IllegalStateException("Could not read PDF from storage: " + file.filename(), e);
        } finally {
            log.info("download_timing type=evaluation_pdf metadata_ms={} storage_open_ms={}",
                    TimeUnit.NANOSECONDS.toMillis(storageStart - start),
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - storageStart));
        }
    }

    private SubmissionService.DownloadMetadata findStudentPdfMetadata(String studentId, String week, Integer semester, Integer sessionYear,
                                                                    Long courseId, User actor) {
        String normalizedId = studentId.trim().toUpperCase();
        WeekInfo weekInfo = normalizeWeek(week);
        int targetSemester = resolveLookupSemester(normalizedId, weekInfo.displayName(), semester);
        List<StudentEvaluation> evals = findEvaluations(normalizedId, weekInfo.displayName(), targetSemester, sessionYear, courseId, actor);
        StudentEvaluation eval = evals.isEmpty() ? null : evals.get(0);
        int session = sessionYear != null ? sessionYear
                : eval != null ? eval.effectiveSessionYear() : AcademicScope.latestSessionYear(targetSemester);
        Submission matchingSubmission = findSubmission(normalizedId, weekInfo.weekNumber(),
                eval == null ? null : parseSectionNumber(eval.getSectionId()), targetSemester, session,
                eval == null || targetSemester == 2 && courseId != null ? courseId : eval.getCourseId(), actor);

        if (matchingSubmission == null) {
            throw new ResourceNotFoundException("No submission found for student " + normalizedId + " in " + weekInfo.displayName());
        }

        SubmissionFile pdfFile = findPdfFile(matchingSubmission);
        if (pdfFile == null) {
            throw new ResourceNotFoundException("No PDF report file found in submission for student " + normalizedId + " in " + weekInfo.displayName());
        }

        String storageKey = pdfFile.getEffectiveStorageKey();

        log.info("Authorized PDF download submissionId={} type=pdf", matchingSubmission.getId());

        return new SubmissionService.DownloadMetadata(storageKey, pdfFile.getOriginalFilename(), "application/pdf");
    }

    /**
     * Saves or updates teacher feedback for a specific (studentId, week, semester).
     */
    @Transactional
    public TeacherFeedbackResponse saveFeedback(TeacherFeedbackRequest request, String teacherEmail) {
        return saveFeedback(request, teacherEmail, null);
    }

    @Transactional
    public TeacherFeedbackResponse saveFeedback(TeacherFeedbackRequest request, String teacherEmail, User actor) {
        String normalizedId = request.getStudentId().trim().toUpperCase();
        WeekInfo weekInfo = normalizeWeek(request.getWeek());
        evaluationRepository.lockReport(normalizedId, weekInfo.displayName());
        int targetSemester = resolveLookupSemester(normalizedId, weekInfo.displayName(), request.getSemester());
        Long subject = request.getCourseId();
        List<StudentEvaluation> evals = findEvaluations(normalizedId, weekInfo.displayName(), targetSemester,
                request.getSessionYear(), subject, actor);
        if (!evals.isEmpty()) {
            subject = evals.get(0).getCourseId();
        } else if (subject != null) {
            // Without a visible report, the subject must still be one this teacher teaches.
            allowedCourses(actor, normalizedId, request.getSessionYear(), targetSemester, subject);
            // Semester 1 imports name no subject, so feedback written before them must not name one either.
            if (targetSemester == 1) subject = null;
        }
        final int session = request.getSessionYear() != null ? request.getSessionYear()
                : !evals.isEmpty() ? evals.get(0).effectiveSessionYear() : AcademicScope.latestSessionYear(targetSemester);
        final Long course = subject;

        TeacherFeedback feedback = findFeedback(normalizedId, weekInfo.displayName(), targetSemester, session, course)
                .orElseGet(() -> TeacherFeedback.builder()
                        .studentId(normalizedId)
                        .week(weekInfo.displayName())
                        .semester(targetSemester)
                        .sessionYear(session)
                        .courseId(course)
                        .build()
                );

        String wanted = feedbackVersion(Boolean.TRUE.equals(request.getReviewed()), request.getFeedbackText());
        String stored = feedbackVersion(feedback.isReviewed(), feedback.getFeedbackText());
        // Sending the same text again, after a lost answer, is no conflict.
        if (request.getVersion() != null && !request.getVersion().equals(stored) && !wanted.equals(stored)) {
            throw new com.selva.authportal.exception.ConflictException("Someone else changed this feedback in the meantime. Look at the saved feedback before you save yours.");
        }

        feedback.setReviewed(Boolean.TRUE.equals(request.getReviewed()));
        feedback.setFeedbackText(request.getFeedbackText());
        feedback.setTeacherEmail(teacherEmail);
        TeacherFeedback saved = feedbackRepository.save(feedback);
        log.info("Saved teacher feedback id={} week={} reviewed={}", saved.getId(), weekInfo.displayName(), saved.isReviewed());

        if (request.getFinalScore() != null && !request.getFinalScore().isBlank()) {
            applyScore(evals, ScoreUpdateRequest.builder().finalScore(request.getFinalScore())
                    .numericScore(request.getNumericScore()).objectiveScore(request.getObjectiveScore())
                    .problemUnderstandingScore(request.getProblemUnderstandingScore()).logicScore(request.getLogicScore())
                    .variablesScore(request.getVariablesScore()).observationScore(request.getObservationScore())
                    .totalScore(request.getTotalScore()).build());
        }

        // A draft is not final, so nothing is sent for it.
        if (eventPublisher != null && saved.isReviewed()) {
            eventPublisher.publishEvent(new com.selva.authportal.event.FeedbackSavedEvent(
                    normalizedId, weekInfo.displayName(), targetSemester, session, course));
        }

        TeacherFeedbackResponse response = TeacherFeedbackResponse.fromEntity(saved);
        response.setVersion(wanted);
        return response;
    }

    private static String version(String... values) {
        return UUID.nameUUIDFromBytes(String.join("\u0000", values).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
    }

    /** No feedback yet and empty feedback are the same. */
    static String feedbackVersion(boolean reviewed, String text) {
        return version(String.valueOf(reviewed), text == null ? "" : text);
    }

    private static String marksVersion(List<StudentEvaluation> evals) {
        return version(evals.stream().sorted(Comparator.comparing(StudentEvaluation::getProvider, Comparator.nullsFirst(Comparator.naturalOrder())))
                .flatMap(e -> java.util.stream.Stream.of(e.getProvider(), e.getFinalScore(), e.getTotalScore(), e.getObjectiveScore(),
                        e.getProblemUnderstandingScore(), e.getLogicScore(), e.getVariablesScore(), e.getObservationScore()))
                .map(String::valueOf).toArray(String[]::new));
    }

    /** Writes the teacher's marks to every AI model's record of this one report. */
    private void applyScore(List<StudentEvaluation> evals, ScoreUpdateRequest request) {
        double numericScore = validateAndExtractNumericScore(request.getFinalScore(), request.getNumericScore());
        String finalScore = formatFinalScoreString(request.getFinalScore(), numericScore);
        requireSameScale(evals, finalScore);
        requireSection(evals, StudentEvaluation::getObjectiveScore, request.getObjectiveScore());
        requireSection(evals, StudentEvaluation::getProblemUnderstandingScore, request.getProblemUnderstandingScore());
        requireSection(evals, StudentEvaluation::getLogicScore, request.getLogicScore());
        requireSection(evals, StudentEvaluation::getVariablesScore, request.getVariablesScore());
        requireSection(evals, StudentEvaluation::getObservationScore, request.getObservationScore());
        if (request.getTotalScore() != null) requireWithinMaximum(request.getTotalScore());
        for (StudentEvaluation eval : evals) {
            if (sameMarks(eval, request, finalScore)) continue;
            String before = eval.getFinalScore();
            eval.setFinalScore(finalScore);
            if (request.getObjectiveScore() != null) eval.setObjectiveScore(request.getObjectiveScore().trim());
            if (request.getProblemUnderstandingScore() != null) eval.setProblemUnderstandingScore(request.getProblemUnderstandingScore().trim());
            if (request.getLogicScore() != null) eval.setLogicScore(request.getLogicScore().trim());
            if (request.getVariablesScore() != null) eval.setVariablesScore(request.getVariablesScore().trim());
            if (request.getObservationScore() != null) eval.setObservationScore(request.getObservationScore().trim());
            if (request.getTotalScore() != null) eval.setTotalScore(request.getTotalScore().trim());
            eval.setScoreEditedAt(java.time.Instant.now());
            evaluationRepository.save(eval);
            if (audit != null && !Objects.equals(before, finalScore)) {
                audit.done("MARKS_CHANGED", "EVALUATION", eval.getId(), "from " + before + " to " + finalScore);
            }
        }
    }

    private static final Pattern MARK = Pattern.compile("^\\s*(-?\\d+(?:\\.\\d+)?)\\s*(?:/\\s*(\\d+(?:\\.\\d+)?))?\\s*$");
    private static final Pattern STORED_MARK = Pattern.compile("^\\s*(-?\\d+(?:\\.\\d+)?)\\s*(?:/\\s*(\\d+(?:\\.\\d+)?))?");

    /** Marks are never converted: a new mark is out of the maximum the report already has, or out of 10 when it names none. */
    private static void requireSameScale(List<StudentEvaluation> evals, String wanted) {
        double max = requireWithinMaximum(wanted);
        var recorded = evals.stream().map(e -> maximumOf(e.getFinalScore())).map(m -> m == null ? 10 : m).distinct().toList();
        if (recorded.size() > 1) {
            throw new IllegalArgumentException("The reports of the AI models use different maximum marks (" + recorded.stream()
                    .map(EvaluationService::number).collect(Collectors.joining(" and ")) + "), so one mark cannot be saved for both.");
        }
        if (max != recorded.getFirst()) {
            throw new IllegalArgumentException("The final mark of this report is out of " + number(recorded.getFirst())
                    + ", not out of " + number(max) + ".");
        }
    }

    /** The section marks of one report are written to every model's record, so the maximum has to be known from one of them. */
    private static void requireSection(List<StudentEvaluation> evals, java.util.function.Function<StudentEvaluation, String> section,
                                       String wanted) {
        if (wanted == null) return;
        if (evals.stream().allMatch(e -> wanted.trim().equals(section.apply(e)))) return;
        double max = requireWithinMaximum(wanted);
        var recorded = evals.stream().map(e -> maximumOf(section.apply(e))).filter(Objects::nonNull).toList();
        if (!recorded.isEmpty() && !recorded.contains(max)) {
            throw new IllegalArgumentException("This section mark is out of " + number(recorded.getFirst()) + ", not out of " + number(max) + ".");
        }
    }

    /** Returns the maximum of a mark such as 15.5 / 20. */
    private static double requireWithinMaximum(String wanted) {
        Matcher mark = MARK.matcher(wanted);
        if (!mark.matches() || mark.group(2) == null) throw new IllegalArgumentException("Enter the mark as a number, for example 8 / 10.");
        double score = Double.parseDouble(mark.group(1)), max = Double.parseDouble(mark.group(2));
        if (max <= 0 || score < 0 || score > max) throw new IllegalArgumentException("Enter a mark from 0 to " + number(max) + ".");
        return max;
    }

    /** The maximum a stored mark names, also when words follow it. */
    private static Double maximumOf(String stored) {
        Matcher mark = STORED_MARK.matcher(stored == null ? "" : stored);
        return mark.find() && mark.group(2) != null ? Double.valueOf(mark.group(2)) : null;
    }

    private static String number(double value) {
        return java.math.BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
    }

    /** Saving a form without touching the marks must not count as a change of marks. */
    private static boolean sameMarks(StudentEvaluation eval, ScoreUpdateRequest request, String finalScore) {
        return sameMark(eval.getFinalScore(), finalScore) && sameMark(eval.getObjectiveScore(), request.getObjectiveScore())
                && sameMark(eval.getProblemUnderstandingScore(), request.getProblemUnderstandingScore())
                && sameMark(eval.getLogicScore(), request.getLogicScore()) && sameMark(eval.getVariablesScore(), request.getVariablesScore())
                && sameMark(eval.getObservationScore(), request.getObservationScore()) && sameMark(eval.getTotalScore(), request.getTotalScore());
    }

    private static boolean sameMark(String stored, String sent) {
        if (sent == null || sent.trim().equals(stored)) return true;
        Matcher a = MARK.matcher(stored == null ? "" : stored);
        Matcher b = MARK.matcher(sent);
        return a.matches() && b.matches() && Double.parseDouble(a.group(1)) == Double.parseDouble(b.group(1))
                && a.group(2) != null && b.group(2) != null && Double.parseDouble(a.group(2)) == Double.parseDouble(b.group(2));
    }

    /**
     * Updates the final awarded score and section-by-section breakdown for a student evaluation report.
     */
    @Transactional
    public SingleStudentReportResponse updateScore(ScoreUpdateRequest request, String teacherEmail) {
        return updateScore(request, teacherEmail, null);
    }

    @Transactional
    public SingleStudentReportResponse updateScore(ScoreUpdateRequest request, String teacherEmail, User actor) {
        String normalizedId = request.getStudentId().trim().toUpperCase();
        WeekInfo weekInfo = normalizeWeek(request.getWeek());
        evaluationRepository.lockReport(normalizedId, weekInfo.displayName());
        int targetSemester = resolveLookupSemester(normalizedId, weekInfo.displayName(), request.getSemester());
        List<StudentEvaluation> evals = findEvaluations(normalizedId, weekInfo.displayName(), targetSemester,
                request.getSessionYear(), request.getCourseId(), actor);
        if (evals.isEmpty()) {
            throw new ResourceNotFoundException(
                    "Evaluation not found for student " + normalizedId + " and " + weekInfo.displayName() + " (Semester " + targetSemester + ")"
            );
        }

        String finalScore = formatFinalScoreString(request.getFinalScore(), validateAndExtractNumericScore(request.getFinalScore(), request.getNumericScore()));
        if (request.getVersion() != null && !request.getVersion().equals(marksVersion(evals))
                && !evals.stream().allMatch(e -> sameMarks(e, request, finalScore))) {
            throw new com.selva.authportal.exception.ConflictException("Someone else changed these marks in the meantime. Look at the saved marks before you change them.");
        }
        applyScore(evals, request);
        return getStudentReport(normalizedId, weekInfo.displayName(), null, targetSemester,
                evals.get(0).effectiveSessionYear(), evals.get(0).getCourseId(), actor);
    }

    public static double validateAndExtractNumericScore(String finalScore, Double directNumeric) {
        Double scoreVal = directNumeric;
        double max = 10;
        if (finalScore != null && !finalScore.trim().isEmpty()) {
            Matcher m = Pattern.compile("^\\s*(-?[0-9]+(?:\\.[0-9]+)?)").matcher(finalScore.trim());
            Double written = m.find() ? Double.valueOf(m.group(1)) : null;
            if (written != null && directNumeric != null && Math.abs(written - directNumeric) > 0.005) {
                throw new IllegalArgumentException("The two forms of the final mark do not agree.");
            }
            if (scoreVal == null) scoreVal = written;
            // Whether this report may have another maximum than 10 is checked against its stored mark.
            Matcher whole = MARK.matcher(finalScore);
            if (whole.matches() && whole.group(2) != null) max = Math.max(10, Double.parseDouble(whole.group(2)));
        }

        if (scoreVal == null) {
            throw new IllegalArgumentException("A valid numeric score is required.");
        }

        if (scoreVal < 0.0 || scoreVal > max) {
            throw new IllegalArgumentException("Score must be between 0 and " + number(max) + " (received: " + scoreVal + ").");
        }

        return scoreVal;
    }

    public static String formatFinalScoreString(String finalScore, double validatedNumeric) {
        String trimmed = (finalScore != null) ? finalScore.trim() : "";
        if (trimmed.contains("/")) {
            return trimmed;
        }
        if (validatedNumeric == Math.floor(validatedNumeric) && !Double.isInfinite(validatedNumeric)) {
            return String.format("%.0f / 10", validatedNumeric);
        }
        return validatedNumeric + " / 10";
    }

    /**
     * Deletes an evaluation report (optionally scoped to provider) and associated teacher feedback.
     */
    @Transactional
    public void deleteStudentReport(String studentId, String week) {
        deleteStudentReport(studentId, week, null, null);
    }

    @Transactional
    public void deleteStudentReport(String studentId, String week, String provider) {
        deleteStudentReport(studentId, week, provider, null);
    }

    @Transactional
    public void deleteStudentReport(String studentId, String week, String provider, Integer semester) {
        deleteStudentReport(studentId, week, provider, semester, null);
    }

    @Transactional
    public void deleteStudentReport(String studentId, String week, String provider, Integer semester, User actor) {
        deleteStudentReport(studentId, week, provider, semester, null, actor);
    }

    @Transactional
    public void deleteStudentReport(String studentId, String week, String provider, Integer semester, Integer sessionYear, User actor) {
        deleteStudentReport(studentId, week, provider, semester, sessionYear, null, actor);
    }

    @Transactional
    public void deleteStudentReport(String studentId, String week, String provider, Integer semester, Integer sessionYear,
                                    Long courseId, User actor) {
        String normalizedId = studentId.trim().toUpperCase();
        WeekInfo weekInfo = normalizeWeek(week);
        int targetSemester = resolveLookupSemester(normalizedId, weekInfo.displayName(), semester);
        List<StudentEvaluation> report = findEvaluations(normalizedId, weekInfo.displayName(), targetSemester, sessionYear,
                courseId, actor);
        List<StudentEvaluation> chosen = provider == null || provider.isBlank() ? report
                : report.stream().filter(e -> provider.trim().equalsIgnoreCase(e.getProvider())).toList();
        if (chosen.isEmpty()) {
            throw new ResourceNotFoundException("Evaluation not found for student " + normalizedId + " and " + weekInfo.displayName() + ".");
        }
        deleteReport(chosen, chosen.size() == report.size());
    }

    /** Deletes the given records of one report, and its feedback when nothing of the report is left. */
    private void deleteReport(List<StudentEvaluation> records, boolean wholeReport) {
        StudentEvaluation first = records.get(0);
        TeacherFeedback feedback = findFeedback(first.getStudentId(), first.getWeek(), first.getSemester(),
                first.effectiveSessionYear(), first.getCourseId()).orElse(null);
        if (feedback != null && feedback.isReviewed()) {
            throw new com.selva.authportal.exception.ConflictException(
                    "This report was already reviewed by a teacher. Mark it as not reviewed before deleting it.");
        }
        if (audit != null) {
            records.forEach(e -> audit.done("EVALUATION_DELETED", "EVALUATION", e.getId(),
                    e.getWeek() + ", semester " + e.getSemester() + ", " + e.getProvider() + ", score " + e.getFinalScore()));
        }
        evaluationRepository.deleteAll(records);
        if (wholeReport && feedback != null) feedbackRepository.delete(feedback);
    }

    /**
     * Deletes all evaluation reports and feedbacks for a student.
     */
    @Transactional
    public void deleteAllReportsForStudent(String studentId) {
        deleteAllReportsForStudent(studentId, null);
    }

    @Transactional
    public void deleteAllReportsForStudent(String studentId, User actor) {
        String normalizedId = studentId.trim().toUpperCase(Locale.ROOT);
        boolean limited = actor != null && TeacherAccessService.isLimited(actor);
        Map<String, List<StudentEvaluation>> reports = new LinkedHashMap<>();
        for (StudentEvaluation e : evaluationRepository.findByStudentId(normalizedId)) {
            if (limited && !isTaught(access.students(actor.getId(), e.effectiveSessionYear(), e.getSemester(), normalizedId),
                    normalizedId, e.getCourseId())) continue;
            reports.computeIfAbsent(feedbackKey(normalizedId, e.getWeek(), e.getSemester(), e.effectiveSessionYear(),
                    e.getCourseId()), key -> new ArrayList<>()).add(e);
        }
        if (reports.isEmpty()) {
            if (limited) allowedCourses(actor, normalizedId, null, AcademicScope.currentSemester(), null);
            throw new ResourceNotFoundException("No evaluation reports found for student " + normalizedId + ".");
        }
        reports.values().forEach(records -> deleteReport(records, true));
        log.info("Deleted {} evaluation reports of one student", reports.size());
    }
}
