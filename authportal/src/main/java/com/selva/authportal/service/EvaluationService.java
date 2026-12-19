package com.selva.authportal.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.selva.authportal.dto.*;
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

    /**
     * Uploads and parses evaluation JSON from a MultipartFile.
     */
    @Transactional
    public EvaluationUploadResponse processJsonUpload(MultipartFile file) throws IOException {
        return processJsonUpload(file, null, null);
    }

    /**
     * Uploads and parses evaluation JSON from a MultipartFile with optional forced provider.
     */
    @Transactional
    public EvaluationUploadResponse processJsonUpload(MultipartFile file, String forcedProvider) throws IOException {
        return processJsonUpload(file, forcedProvider, null);
    }

    /**
     * Uploads and parses evaluation JSON from a MultipartFile with optional forced provider and semester.
     */
    @Transactional
    public EvaluationUploadResponse processJsonUpload(MultipartFile file, String forcedProvider, Integer semester) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Uploaded JSON file is empty.");
        }
        String jsonContent = new String(file.getBytes(), StandardCharsets.UTF_8);
        return processJsonString(jsonContent, forcedProvider, semester);
    }

    /**
     * Uploads and parses evaluation JSON from a raw JSON string.
     */
    @Transactional
    public EvaluationUploadResponse processJsonString(String jsonContent) throws IOException {
        return processJsonString(jsonContent, null, null);
    }

    @Transactional
    public EvaluationUploadResponse processJsonString(String jsonContent, String forcedProvider) throws IOException {
        return processJsonString(jsonContent, forcedProvider, null);
    }

    private record StudentEvaluationInput(String studentId, JsonNode node) {}

    private record StudentCohort(String branch, String year, String section) {}

    /**
     * Uploads and parses evaluation JSON with optional forced provider and semester.
     * Supports both Schema 2.0 (Gemini, Ollama object dictionaries) and Schema 1.0 (arrays).
     */
    @Transactional
    public EvaluationUploadResponse processJsonString(String jsonContent, String forcedProvider, Integer semester) throws IOException {
        JsonNode root = objectMapper.readTree(jsonContent);
        List<StudentEvaluationInput> studentInputs = new ArrayList<>();
        String rootWeek = null;
        String rootSection = null;
        Integer rootSemester = semester != null ? resolveSemester(semester) : null;
        String rootProvider = (forcedProvider != null && !forcedProvider.trim().isEmpty())
                ? forcedProvider.trim().toLowerCase()
                : null;

        if (root.isObject()) {
            if (root.hasNonNull("week_id")) rootWeek = root.get("week_id").asText();
            else if (root.hasNonNull("week")) rootWeek = root.get("week").asText();

            if (root.hasNonNull("section_id")) rootSection = root.get("section_id").asText();
            else if (root.hasNonNull("section")) rootSection = root.get("section").asText();

            if (rootSemester == null && root.hasNonNull("semester")) {
                rootSemester = resolveSemester(root.get("semester").asInt());
            }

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

        Set<String> processedWeeks = new LinkedHashSet<>();
        int count = 0;

        for (StudentEvaluationInput input : studentInputs) {
            String studentId = input.studentId();
            JsonNode sNode = input.node();

            if (studentId == null && sNode.hasNonNull("student_id")) {
                studentId = sNode.get("student_id").asText();
            }
            if (studentId == null || studentId.trim().isEmpty()) {
                continue;
            }
            studentId = studentId.trim().toUpperCase();

            // Determine provider: forced provider -> root provider -> student node provider -> default "gemini"
            String itemProvider = rootProvider;
            if (itemProvider == null && sNode.hasNonNull("provider")) {
                itemProvider = sNode.get("provider").asText().trim().toLowerCase();
            }
            if (itemProvider == null || itemProvider.isEmpty()) {
                itemProvider = "gemini";
            }

            String rawWeek = null;
            if (sNode.hasNonNull("week_id")) rawWeek = sNode.get("week_id").asText();
            else if (sNode.hasNonNull("week")) rawWeek = sNode.get("week").asText();
            else rawWeek = rootWeek;

            WeekInfo weekInfo = normalizeWeek(rawWeek);
            processedWeeks.add(weekInfo.displayName());

            String sectionId = null;
            if (sNode.hasNonNull("section_id")) sectionId = sNode.get("section_id").asText();
            else if (sNode.hasNonNull("section")) sectionId = sNode.get("section").asText();
            else sectionId = rootSection;

            String modelName = sNode.hasNonNull("model_name") ? sNode.get("model_name").asText() : null;
            String grade = sNode.hasNonNull("grade") ? sNode.get("grade").asText() : null;
            String status = sNode.hasNonNull("status") ? sNode.get("status").asText() : null;

            // Extract scores and assessment
            ParsedScores scores = parseScores(sNode);

            final String studentIdToSave = studentId;
            final String weekToSave = weekInfo.displayName();
            final String providerToSave = itemProvider;
            final int semesterToSave = semester != null
                    ? rootSemester
                    : (sNode.hasNonNull("semester")
                        ? resolveSemester(sNode.get("semester").asInt())
                        : (rootSemester != null ? rootSemester : AcademicScope.currentSemester()));

            // Multi-provider & semester uniqueness: (student_id, week, provider, semester)
            Optional<StudentEvaluation> existingOpt = evaluationRepository.findByStudentIdAndWeekAndProviderAndSemester(
                    studentIdToSave, weekToSave, providerToSave, semesterToSave
            );

            StudentEvaluation evaluation = existingOpt.orElseGet(() -> StudentEvaluation.builder()
                    .studentId(studentIdToSave)
                    .week(weekToSave)
                    .provider(providerToSave)
                    .semester(semesterToSave)
                    .build()
            );

            evaluation.setWeekNumber(weekInfo.weekNumber());
            evaluation.setSemester(semesterToSave);
            evaluation.setSectionId(sectionId);
            evaluation.setProvider(providerToSave);
            evaluation.setModelName(modelName);
            evaluation.setGrade(grade);
            evaluation.setStatus(status);
            evaluation.setObjectiveScore(scores.objectiveScore());
            evaluation.setProblemUnderstandingScore(scores.problemUnderstandingScore());
            evaluation.setLogicScore(scores.logicScore());
            evaluation.setVariablesScore(scores.variablesScore());
            evaluation.setObservationScore(scores.observationScore());
            evaluation.setTotalScore(scores.totalScore());
            evaluation.setFinalScore(scores.finalScore());
            evaluation.setAssessment(scores.assessment());
            evaluation.setRawJson(sNode.toString());

            evaluationRepository.save(evaluation);
            count++;
        }

        int responseSemester = rootSemester != null ? rootSemester : AcademicScope.currentSemester();
        log.info("Processed {} student evaluations for provider '{}' (semester {}) across weeks: {}",
                count, rootProvider, responseSemester, processedWeeks);

        return EvaluationUploadResponse.builder()
                .success(true)
                .message("Successfully processed " + count + " " + (rootProvider != null ? rootProvider.toUpperCase() : "AI") + " evaluations (Semester " + responseSemester + ").")
                .processedCount(count)
                .semester(responseSemester)
                .weeks(new ArrayList<>(processedWeeks))
                .build();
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
     * Semester 1 and ADMIN requests preserve the existing institution-wide grid.
     * Semester 2+ TEACHER requests return only students enrolled in the teacher's assigned classes.
     */
    @Transactional(readOnly = true)
    public TeacherEvaluationGridResponse getEvaluationGrid(Integer requestedSemester, User actor) {
        return getEvaluationGrid(requestedSemester, null, actor);
    }

    /**
     * Builds the session- and semester-scoped teacher evaluation grid response.
     * Semester 1 of every academic year and ADMIN requests preserve the existing institution-wide grid.
     * Semester 2 of the selected academic session for TEACHER requests returns only students enrolled
     * in the teacher's assigned classes for that session and semester.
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

        int selectedSessionYear;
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
        } else if (distinctSemesters.contains(currentSem) || (isTeacher && assignedSemesters.contains(currentSem))) {
            selectedSem = currentSem;
        } else if (!distinctSemesters.isEmpty()) {
            selectedSem = distinctSemesters.get(distinctSemesters.size() - 1);
        } else if (!assignedSemesters.isEmpty()) {
            selectedSem = assignedSemesters.get(assignedSemesters.size() - 1);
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
        findAllAcademicSessionYears().stream().filter(Objects::nonNull).forEach(sessionYearOptions::add);

        boolean teacherScoped = isTeacher && selectedSem == 2;
        boolean adminAllEnrolledSem2 = isAdmin && selectedSem == 2;
        List<TeacherEvaluationGridResponse.SubjectOption> availableSubjects = selectedSem == 2
                ? findAvailableSubjects(actor, selectedSessionYear, selectedSem)
                : List.of();
        Long selectedCourseId = requestedCourseId;
        if (selectedCourseId != null && selectedSem == 2) {
            if (isTeacher) {
                assertTeacherCanAccessCourse(actor.getId(), selectedCourseId, selectedSessionYear, selectedSem);
            }
        } else if (selectedSem != 2) {
            selectedCourseId = null;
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
        } else if (adminAllEnrolledSem2) {
            assignedStudents = selectedCourseId != null
                    ? findEnrolledStudentsByCourse(selectedCourseId, selectedSessionYear, selectedSem)
                    : findAllEnrolledStudents(selectedSessionYear, selectedSem);
            if (selectedCourseId != null) {
                allowedStudentIds = assignedStudents.stream()
                        .map(AssignedStudent::studentId)
                        .collect(Collectors.toSet());
            }
        }

        List<StudentEvaluationRepository.EvaluationSummaryProjection> allSummaries =
                (!teacherScoped || !allowedStudentIds.isEmpty())
                        ? evaluationRepository.findAllGridSummariesBySemester(selectedSem)
                        : List.of();
        List<TeacherFeedback> allFeedbacks =
                (!teacherScoped || !allowedStudentIds.isEmpty())
                        ? (selectedCourseId != null
                                ? feedbackRepository.findBySemesterAndCourseId(selectedSem, selectedCourseId)
                                : feedbackRepository.findBySemester(selectedSem))
                        : List.of();

        if (selectedCourseId != null) {
            final Long targetCourseId = selectedCourseId;
            allSummaries = allSummaries.stream()
                    .filter(s -> targetCourseId.equals(s.getCourseId()))
                    .toList();
        }

        if ((teacherScoped || (adminAllEnrolledSem2 && selectedCourseId != null)) && !allowedStudentIds.isEmpty()) {
            Set<String> finalAllowed = allowedStudentIds;
            allSummaries = allSummaries.stream()
                    .filter(s -> s.getStudentId() != null && finalAllowed.contains(s.getStudentId().trim().toUpperCase(Locale.ROOT)))
                    .toList();
            allFeedbacks = allFeedbacks.stream()
                    .filter(fb -> fb.getStudentId() != null && finalAllowed.contains(fb.getStudentId().trim().toUpperCase(Locale.ROOT)))
                    .toList();
        } else if (adminAllEnrolledSem2 && selectedCourseId != null) {
            allSummaries = List.of();
            allFeedbacks = List.of();
        }

        // Map feedback by key "studentId::week"
        Map<String, TeacherFeedback> feedbackMap = allFeedbacks.stream()
                .collect(Collectors.toMap(
                        fb -> fb.getStudentId() + "::" + fb.getWeek(),
                        fb -> fb,
                        (existing, replacement) -> replacement
                ));

        // Distinct weeks sorted by weekNumber ASC then week ASC
        List<String> sortedWeeks = allSummaries.stream()
                .map(e -> new WeekInfo(e.getWeek(), e.getWeekNumber() != null ? e.getWeekNumber() : 1))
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
            log.warn("Could not pre-load users for evaluation grid: {}", e.getMessage());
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
                        WHERE s.semester = :semester
                        ORDER BY s.session_year ASC, e.student_id ASC
                        """, Map.of("semester", selectedSem)).forEach(r -> mergeCohort(
                        cohortMap,
                        strVal(r.get("studentId")),
                        strVal(r.get("branch")),
                        strVal(r.get("year")),
                        strVal(r.get("section")),
                        true
                ));
            } catch (Exception e) {
                log.debug("Academic roster/enrollment lookup skipped for evaluation grid: {}", e.getMessage());
            }
        }

        // Multi-provider grouping: studentId -> week -> Map<provider, EvaluationSummaryProjection>
        Map<String, Map<String, Map<String, StudentEvaluationRepository.EvaluationSummaryProjection>>> studentWeekProviderMap = new LinkedHashMap<>();

        for (StudentEvaluationRepository.EvaluationSummaryProjection summary : allSummaries) {
            String studentId = summary.getStudentId().trim().toUpperCase(Locale.ROOT);
            String week = summary.getWeek();
            String provider = (summary.getProvider() != null) ? summary.getProvider().toLowerCase() : "gemini";

            studentWeekProviderMap
                    .computeIfAbsent(studentId, k -> new LinkedHashMap<>())
                    .computeIfAbsent(week, k -> new LinkedHashMap<>())
                    .put(provider, summary);
        }

        Map<String, TeacherEvaluationRowDTO> rowMap = new LinkedHashMap<>();

        if (teacherScoped || adminAllEnrolledSem2) {
            for (AssignedStudent assigned : assignedStudents) {
                String key = assigned.studentId();
                UserRepository.StudentDirectoryProjection matchedUser = userMap.get(key);
                String studentName = matchedUser != null && cleanOrNull(matchedUser.getName()) != null
                        ? matchedUser.getName()
                        : cleanOrNull(assigned.name());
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

                Map<String, Map<String, StudentEvaluationRepository.EvaluationSummaryProjection>> weeks = studentWeekProviderMap.get(key);
                if (weeks != null) {
                    populateRowEvaluations(row, key, selectedSem, weeks, feedbackMap);
                }
                rowMap.put(key, row);
            }
        }
        if (!teacherScoped) {
            for (Map.Entry<String, Map<String, Map<String, StudentEvaluationRepository.EvaluationSummaryProjection>>> studentEntry : studentWeekProviderMap.entrySet()) {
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

                populateRowEvaluations(row, studentId, selectedSem, studentEntry.getValue(), feedbackMap);
            }
        }

        Set<String> activeBranches = new TreeSet<>();
        Set<String> activeYears = new TreeSet<>(EvaluationService::compareYears);
        Set<String> activeSections = new TreeSet<>(EvaluationService::compareSections);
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
                .sections(new ArrayList<>(activeSections))
                .cohorts(sortedCohorts)
                .build();
    }

    private void populateRowEvaluations(
            TeacherEvaluationRowDTO row,
            String studentId,
            int selectedSem,
            Map<String, Map<String, StudentEvaluationRepository.EvaluationSummaryProjection>> weeks,
            Map<String, TeacherFeedback> feedbackMap
    ) {
        for (Map.Entry<String, Map<String, StudentEvaluationRepository.EvaluationSummaryProjection>> weekEntry : weeks.entrySet()) {
            String week = weekEntry.getKey();
            Map<String, StudentEvaluationRepository.EvaluationSummaryProjection> provMap = weekEntry.getValue();

            TeacherFeedback fb = feedbackMap.get(studentId + "::" + week);
            boolean reviewed = (fb != null && fb.isReviewed());
            String feedbackText = (fb != null) ? fb.getFeedbackText() : null;

            Map<String, EvaluationCellDTO.ProviderSummaryDTO> providerSummaries = new HashMap<>();
            List<String> availableProviders = new ArrayList<>(provMap.keySet());
            String geminiScore = null;
            String ollamaScore = null;

            for (Map.Entry<String, StudentEvaluationRepository.EvaluationSummaryProjection> pEntry : provMap.entrySet()) {
                String pName = pEntry.getKey();
                StudentEvaluationRepository.EvaluationSummaryProjection pSum = pEntry.getValue();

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

            StudentEvaluationRepository.EvaluationSummaryProjection primary = provMap.get("gemini");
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

            row.getEvaluations().put(week, cell);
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
            log.debug("Could not lookup assigned semesters for teacher {}: {}", teacherId, e.getMessage());
            return List.of();
        }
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
            log.debug("Could not lookup assigned session years for teacher {}: {}", teacherId, e.getMessage());
            return List.of();
        }
    }

    private List<Integer> findAllAcademicSessionYears() {
        if (jdbc == null) return List.of();
        try {
            return jdbc.queryForList("""
                    SELECT DISTINCT session_year
                    FROM academic_sections
                    ORDER BY session_year ASC
                    """, Map.of(), Integer.class);
        } catch (Exception e) {
            log.debug("Could not lookup academic session years: {}", e.getMessage());
            return List.of();
        }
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

    private List<AssignedStudent> findAllEnrolledStudents(int sessionYear, int semester) {
        if (jdbc == null) return List.of();
        List<Map<String, Object>> rows = jdbc.queryForList("""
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
                """, Map.of("sessionYear", sessionYear, "semester", semester));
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

    private boolean isStudentAssignedToTeacher(Long teacherId, String studentId, int sessionYear, int semester) {
        if (jdbc == null || teacherId == null || studentId == null) return false;
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(1)
                FROM academic_lab_faculty f
                JOIN academic_labs l ON l.id = f.lab_id
                JOIN academic_sections s ON s.id = l.section_id
                JOIN academic_enrollments e ON e.section_id = s.id AND e.session_year = s.session_year AND e.semester = s.semester
                WHERE f.faculty_id = :teacherId
                  AND s.session_year = :sessionYear
                  AND s.semester = :semester
                  AND UPPER(e.student_id) = :studentId
                """, Map.of(
                "teacherId", teacherId,
                "sessionYear", sessionYear,
                "semester", semester,
                "studentId", studentId.trim().toUpperCase(Locale.ROOT)
        ), Integer.class);
        return count != null && count > 0;
    }

    private void assertTeacherCanAccessStudent(User actor, String studentId, Integer sessionYear, int targetSemester) {
        if (actor == null || actor.getRole() != Role.TEACHER || targetSemester != 2) {
            return;
        }
        int targetSession = sessionYear != null ? sessionYear : AcademicScope.currentSessionYear();
        if (!isStudentAssignedToTeacher(actor.getId(), studentId, targetSession, targetSemester)) {
            throw new AccessDeniedException(
                    "You do not have permission to access records for student " + studentId.trim().toUpperCase(Locale.ROOT) + "."
            );
        }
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
     * Locates the exact matching Submission using the student's existing submission metadata:
     * Student ID + Week Number + Section (+ Academic Year/Level if available).
     */
    public Submission findMatchingSubmission(String studentId, Integer weekNumber, Integer sectionNumber, String yearStr) {
        if (studentId == null || weekNumber == null) {
            return null;
        }

        List<Submission> candidates;
        if (sectionNumber != null) {
            candidates = submissionRepository.findByStudentIdIgnoreCaseAndWeekAndSectionOrderByVersionDescUpdatedAtDesc(
                    studentId, weekNumber, sectionNumber
            );
            if (candidates.isEmpty()) {
                candidates = submissionRepository.findByStudentIdIgnoreCaseAndWeekOrderByVersionDescUpdatedAtDesc(
                        studentId, weekNumber
                );
            }
        } else {
            candidates = submissionRepository.findByStudentIdIgnoreCaseAndWeekOrderByVersionDescUpdatedAtDesc(
                    studentId, weekNumber
            );
        }

        if (candidates.isEmpty()) {
            return null;
        }

        if (yearStr != null && !yearStr.trim().isEmpty()) {
            try {
                YearLevel targetYear = YearLevel.valueOf(yearStr.trim().toUpperCase());
                for (Submission sub : candidates) {
                    if (sub.getYear() == targetYear) {
                        return sub;
                    }
                }
            } catch (IllegalArgumentException ignored) {}
        }

        return candidates.get(0);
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
        assertTeacherCanAccessStudent(actor, normalizedId, sessionYear, targetSemester);
        if (courseId != null && targetSemester == 2 && actor != null && actor.getRole() == Role.TEACHER) {
            int sy = sessionYear != null ? sessionYear : AcademicScope.currentSessionYear();
            assertTeacherCanAccessCourse(actor.getId(), courseId, sy, targetSemester);
        }

        List<StudentEvaluation> allEvals = (courseId != null && targetSemester == 2)
                ? evaluationRepository.findAllByStudentIdAndWeekAndSemesterAndCourseId(
                        normalizedId, weekInfo.displayName(), targetSemester, courseId)
                : evaluationRepository.findAllByStudentIdAndWeekAndSemester(
                        normalizedId, weekInfo.displayName(), targetSemester);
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

        TeacherFeedback fb = (courseId != null && targetSemester == 2)
                ? feedbackRepository.findByStudentIdAndWeekAndSemesterAndCourseId(
                        normalizedId, weekInfo.displayName(), targetSemester, courseId).orElse(null)
                : feedbackRepository.findByStudentIdAndWeekAndSemester(
                        normalizedId, weekInfo.displayName(), targetSemester).orElse(null);

        // 1. Authoritative mapping: Student + Week + Section -> Submission -> SubmissionFile(PDF_REPORT)
        Integer sectionNumber = parseSectionNumber(eval.getSectionId());
        String yearStr = null;
        for (StudentEvaluation e : allEvals) {
            if (e.getRawJson() != null && !e.getRawJson().isEmpty()) {
                try {
                    JsonNode sNode = objectMapper.readTree(e.getRawJson());
                    if (sNode.hasNonNull("year")) yearStr = sNode.get("year").asText();
                    else if (sNode.hasNonNull("year_level")) yearStr = sNode.get("year_level").asText();
                    if (yearStr != null) break;
                } catch (Exception ignored) {}
            }
        }

        Submission matchingSubmission = findMatchingSubmission(eval.getStudentId(), eval.getWeekNumber(), sectionNumber, yearStr);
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

        // 2. Build multi-provider bundled reports map for instant 0ms client-side switching
        Map<String, SingleStudentReportResponse> reportsMap = new LinkedHashMap<>();
        for (StudentEvaluation e : allEvals) {
            SingleStudentReportResponse r = buildSingleReportDto(e, availableProviders, pdfAvailable, pdfFilename, submissionId, submissionFileId, fb);
            String pKey = e.getProvider() != null ? e.getProvider().toLowerCase() : "default";
            reportsMap.put(pKey, r);
        }

        // 3. Build active report and attach bundled reports map
        SingleStudentReportResponse activeReport = buildSingleReportDto(eval, availableProviders, pdfAvailable, pdfFilename, submissionId, submissionFileId, fb);
        activeReport.setReports(reportsMap);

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
                log.warn("Failed to parse rawJson for student {} and week {}: {}", eval.getStudentId(), eval.getWeek(), e.getMessage());
            }
        }

        return SingleStudentReportResponse.builder()
                .studentId(eval.getStudentId())
                .week(eval.getWeek())
                .semester(eval.getSemester())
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
        long start = System.nanoTime();
        var file = transactionTemplate == null ? findStudentPdfMetadata(studentId, week, semester, sessionYear, actor)
                : transactionTemplate.execute(status -> findStudentPdfMetadata(studentId, week, semester, sessionYear, actor));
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

    private SubmissionService.DownloadMetadata findStudentPdfMetadata(String studentId, String week, Integer semester, Integer sessionYear, User actor) {
        String normalizedId = studentId.trim().toUpperCase();
        WeekInfo weekInfo = normalizeWeek(week);
        int targetSemester = resolveLookupSemester(normalizedId, weekInfo.displayName(), semester);
        assertTeacherCanAccessStudent(actor, normalizedId, sessionYear, targetSemester);

        List<StudentEvaluation> evals = evaluationRepository.findAllByStudentIdAndWeekAndSemester(
                normalizedId, weekInfo.displayName(), targetSemester
        );
        if (evals.isEmpty() && semester == null) {
            evals = evaluationRepository.findAllByStudentIdAndWeek(normalizedId, weekInfo.displayName());
        }
        Submission matchingSubmission = null;

        if (!evals.isEmpty()) {
            StudentEvaluation eval = evals.get(0);
            Integer sectionNumber = parseSectionNumber(eval.getSectionId());
            String yearStr = null;
            if (eval.getRawJson() != null && !eval.getRawJson().isEmpty()) {
                try {
                    JsonNode sNode = objectMapper.readTree(eval.getRawJson());
                    if (sNode.hasNonNull("year")) yearStr = sNode.get("year").asText();
                    else if (sNode.hasNonNull("year_level")) yearStr = sNode.get("year_level").asText();
                } catch (Exception ignored) {}
            }
            matchingSubmission = findMatchingSubmission(eval.getStudentId(), eval.getWeekNumber(), sectionNumber, yearStr);
        }

        if (matchingSubmission == null) {
            List<Submission> directSubs = submissionRepository.findByStudentIdIgnoreCaseAndWeekOrderByVersionDescUpdatedAtDesc(
                    normalizedId, weekInfo.weekNumber()
            );
            if (!directSubs.isEmpty()) {
                matchingSubmission = directSubs.get(0);
            }
        }

        if (matchingSubmission == null) {
            throw new ResourceNotFoundException("No submission found for student " + normalizedId + " in " + weekInfo.displayName());
        }

        SubmissionFile pdfFile = findPdfFile(matchingSubmission);
        if (pdfFile == null) {
            throw new ResourceNotFoundException("No PDF report file found in submission for student " + normalizedId + " in " + weekInfo.displayName());
        }

        String storageKey = pdfFile.getEffectiveStorageKey();

        log.info("Authorized PDF download studentId={} week={} submissionId={} storageKey={} type=pdf",
                normalizedId, weekInfo.displayName(), matchingSubmission.getId(), storageKey);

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
        int targetSemester = resolveLookupSemester(normalizedId, weekInfo.displayName(), request.getSemester());
        assertTeacherCanAccessStudent(actor, normalizedId, request.getSessionYear(), targetSemester);

        Long targetCourseId = (targetSemester == 2) ? request.getCourseId() : null;
        if (targetCourseId != null && actor != null && actor.getRole() == Role.TEACHER) {
            int sy = request.getSessionYear() != null ? request.getSessionYear() : AcademicScope.currentSessionYear();
            assertTeacherCanAccessCourse(actor.getId(), targetCourseId, sy, targetSemester);
        }

        TeacherFeedback feedback = (targetCourseId != null
                ? feedbackRepository.findByStudentIdAndWeekAndSemesterAndCourseId(normalizedId, weekInfo.displayName(), targetSemester, targetCourseId)
                : feedbackRepository.findByStudentIdAndWeekAndSemesterAndCourseIdIsNull(normalizedId, weekInfo.displayName(), targetSemester)
                        .or(() -> feedbackRepository.findByStudentIdAndWeekAndSemester(normalizedId, weekInfo.displayName(), targetSemester)))
                .orElseGet(() -> TeacherFeedback.builder()
                        .studentId(normalizedId)
                        .week(weekInfo.displayName())
                        .semester(targetSemester)
                        .courseId(targetCourseId)
                        .build()
                );

        feedback.setReviewed(Boolean.TRUE.equals(request.getReviewed()));
        feedback.setFeedbackText(request.getFeedbackText());
        feedback.setTeacherEmail(teacherEmail);

        TeacherFeedback saved = feedbackRepository.save(feedback);
        log.info("Saved teacher feedback for {} and {} (Semester {}, courseId {}): reviewed={}", normalizedId, weekInfo.displayName(), targetSemester, targetCourseId, saved.isReviewed());

        // If score update is included with feedback submission, persist it across matching evaluation records
        if (request.getFinalScore() != null && !request.getFinalScore().trim().isEmpty()) {
            double numScore = validateAndExtractNumericScore(request.getFinalScore(), request.getNumericScore());
            String formattedScore = formatFinalScoreString(request.getFinalScore(), numScore);
            List<StudentEvaluation> evals = (targetCourseId != null)
                    ? evaluationRepository.findAllByStudentIdAndWeekAndSemesterAndCourseId(
                            normalizedId, weekInfo.displayName(), targetSemester, targetCourseId)
                    : evaluationRepository.findAllByStudentIdAndWeekAndSemester(
                            normalizedId, weekInfo.displayName(), targetSemester);
            for (StudentEvaluation eval : evals) {
                eval.setFinalScore(formattedScore);
                if (request.getObjectiveScore() != null) eval.setObjectiveScore(request.getObjectiveScore().trim());
                if (request.getProblemUnderstandingScore() != null) eval.setProblemUnderstandingScore(request.getProblemUnderstandingScore().trim());
                if (request.getLogicScore() != null) eval.setLogicScore(request.getLogicScore().trim());
                if (request.getVariablesScore() != null) eval.setVariablesScore(request.getVariablesScore().trim());
                if (request.getObservationScore() != null) eval.setObservationScore(request.getObservationScore().trim());
                if (request.getTotalScore() != null) eval.setTotalScore(request.getTotalScore().trim());
                evaluationRepository.save(eval);
            }
        }

        if (eventPublisher != null) {
            eventPublisher.publishEvent(new com.selva.authportal.event.FeedbackSavedEvent(normalizedId, weekInfo.displayName()));
        }

        return TeacherFeedbackResponse.fromEntity(saved);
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
        int targetSemester = resolveLookupSemester(normalizedId, weekInfo.displayName(), request.getSemester());
        assertTeacherCanAccessStudent(actor, normalizedId, request.getSessionYear(), targetSemester);

        Long targetCourseId = (targetSemester == 2) ? request.getCourseId() : null;
        if (targetCourseId != null && actor != null && actor.getRole() == Role.TEACHER) {
            int sy = request.getSessionYear() != null ? request.getSessionYear() : AcademicScope.currentSessionYear();
            assertTeacherCanAccessCourse(actor.getId(), targetCourseId, sy, targetSemester);
        }

        double numericScore = validateAndExtractNumericScore(request.getFinalScore(), request.getNumericScore());
        String formattedFinalScore = formatFinalScoreString(request.getFinalScore(), numericScore);

        List<StudentEvaluation> evals = (targetCourseId != null)
                ? evaluationRepository.findAllByStudentIdAndWeekAndSemesterAndCourseId(
                        normalizedId, weekInfo.displayName(), targetSemester, targetCourseId)
                : evaluationRepository.findAllByStudentIdAndWeekAndSemester(
                        normalizedId, weekInfo.displayName(), targetSemester);
        if (evals.isEmpty()) {
            throw new ResourceNotFoundException(
                    "Evaluation not found for student " + normalizedId + " and " + weekInfo.displayName() + " (Semester " + targetSemester + ")"
            );
        }

        for (StudentEvaluation eval : evals) {
            eval.setFinalScore(formattedFinalScore);
            if (request.getObjectiveScore() != null) eval.setObjectiveScore(request.getObjectiveScore().trim());
            if (request.getProblemUnderstandingScore() != null) eval.setProblemUnderstandingScore(request.getProblemUnderstandingScore().trim());
            if (request.getLogicScore() != null) eval.setLogicScore(request.getLogicScore().trim());
            if (request.getVariablesScore() != null) eval.setVariablesScore(request.getVariablesScore().trim());
            if (request.getObservationScore() != null) eval.setObservationScore(request.getObservationScore().trim());
            if (request.getTotalScore() != null) eval.setTotalScore(request.getTotalScore().trim());
            evaluationRepository.save(eval);
        }

        log.info("Teacher {} updated scores for {} and {} (Semester {}, courseId {}) to {}", teacherEmail, normalizedId, weekInfo.displayName(), targetSemester, targetCourseId, formattedFinalScore);

        return getStudentReport(normalizedId, weekInfo.displayName(), null, targetSemester, request.getSessionYear(), targetCourseId, actor);
    }

    public static double validateAndExtractNumericScore(String finalScore, Double directNumeric) {
        Double scoreVal = directNumeric;
        if (scoreVal == null && finalScore != null && !finalScore.trim().isEmpty()) {
            Matcher m = Pattern.compile("(?i)^\\s*([0-9]+(?:\\.[0-9]+)?)").matcher(finalScore.trim());
            if (m.find()) {
                try {
                    scoreVal = Double.parseDouble(m.group(1));
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("Invalid numeric score format: " + finalScore);
                }
            }
        }

        if (scoreVal == null) {
            throw new IllegalArgumentException("A valid numeric score is required.");
        }

        if (scoreVal < 0.0 || scoreVal > 10.0) {
            throw new IllegalArgumentException("Score must be between 0 and 10 (received: " + scoreVal + ").");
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
        String normalizedId = studentId.trim().toUpperCase();
        WeekInfo weekInfo = normalizeWeek(week);
        int targetSemester = resolveLookupSemester(normalizedId, weekInfo.displayName(), semester);
        assertTeacherCanAccessStudent(actor, normalizedId, sessionYear, targetSemester);

        if (provider != null && !provider.trim().isEmpty()) {
            evaluationRepository.findByStudentIdAndWeekAndProviderAndSemester(
                            normalizedId, weekInfo.displayName(), provider.trim().toLowerCase(), targetSemester)
                    .ifPresent(evaluationRepository::delete);
        } else {
            List<StudentEvaluation> evals = evaluationRepository.findAllByStudentIdAndWeekAndSemester(
                    normalizedId, weekInfo.displayName(), targetSemester
            );
            evaluationRepository.deleteAll(evals);
        }

        List<StudentEvaluation> remaining = evaluationRepository.findAllByStudentIdAndWeekAndSemester(
                normalizedId, weekInfo.displayName(), targetSemester
        );
        if (remaining.isEmpty()) {
            feedbackRepository.findByStudentIdAndWeekAndSemester(normalizedId, weekInfo.displayName(), targetSemester)
                    .ifPresent(feedbackRepository::delete);
        }

        log.info("Deleted evaluation report for {} and {} Semester {} (provider: {})",
                normalizedId, weekInfo.displayName(), targetSemester, provider);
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
        String normalizedId = studentId.trim().toUpperCase();

        List<StudentEvaluation> evals = evaluationRepository.findByStudentId(normalizedId);
        List<TeacherFeedback> fbs = feedbackRepository.findByStudentId(normalizedId);

        if (actor != null && actor.getRole() == Role.TEACHER) {
            evals.stream()
                    .map(StudentEvaluation::getSemester)
                    .filter(Objects::nonNull)
                    .filter(sem -> sem == 2)
                    .distinct()
                    .forEach(sem -> assertTeacherCanAccessStudent(actor, normalizedId, null, sem));
            fbs.stream()
                    .map(TeacherFeedback::getSemester)
                    .filter(Objects::nonNull)
                    .filter(sem -> sem == 2)
                    .distinct()
                    .forEach(sem -> assertTeacherCanAccessStudent(actor, normalizedId, null, sem));
        }

        if (!evals.isEmpty()) {
            evaluationRepository.deleteAll(evals);
        }

        if (!fbs.isEmpty()) {
            feedbackRepository.deleteAll(fbs);
        }

        log.info("Deleted all evaluation reports and feedback for student {}", normalizedId);
    }
}
