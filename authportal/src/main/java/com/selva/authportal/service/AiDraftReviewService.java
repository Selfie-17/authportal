package com.selva.authportal.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.selva.authportal.exception.ConflictException;
import com.selva.authportal.exception.ResourceNotFoundException;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.*;

/**
 * Lets the teachers of a lab turn an AI draft into official marks. Nothing becomes official without their explicit
 * approval, and it is saved through the same review as marks entered by hand, with the same rights and checks.
 */
@Service
@RequiredArgsConstructor
public class AiDraftReviewService {

    private static final BigDecimal MAXIMUM = BigDecimal.valueOf(100);
    private static final Set<String> DECISIONS = Set.of("APPROVED", "REJECTED", "REEVALUATE");

    /** The newest draft of the hand-in h that nobody has decided about yet. */
    static final String WAITING = """
            EXISTS (SELECT 1 FROM lab_evaluation_students d JOIN lab_evaluation_jobs j ON j.id = d.job_id
                    WHERE d.work_id = h.work_id AND d.student_id = h.student_id AND d.revision = h.revision
                      AND d.state = 'EVALUATED' AND j.created_ms >= h.submitted_ms
                      AND NOT EXISTS (SELECT 1 FROM lab_evaluation_reviews v WHERE v.handin_id = h.id AND v.draft_ms >= j.created_ms))
            """;

    private final NamedParameterJdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final AcademicWorkService works;
    private final LabEvaluationService jobs;
    private final V3Tasks v3;
    private final AuditService audit;
    private final EvaluationContexts contexts;

    public record ExperimentReview(String id, BigDecimal mark, String feedback) {}

    /** The version is that of the official review seen on the page; confirmed means existing marks may be replaced. */
    public record Decision(String jobId, String decision, Integer version, BigDecimal marks, String feedback,
                           List<ExperimentReview> experiments, String note, Boolean confirmed) {}

    private record Draft(String jobId, long createdMs, int revision, String evaluator) {}

    /** All drafts of one student's work with their decisions, newest first, for the lab's teachers and administrators. */
    @Transactional(readOnly = true)
    public Map<String, Object> drafts(User actor, long workId, String studentId) {
        var history = works.history(actor, workId, studentId); // refuses staff of other labs
        String student = AcademicScope.required(studentId, 32);
        var result = new LinkedHashMap<String, Object>();
        var params = new MapSqlParameterSource("work", workId).addValue("student", student);
        var reviews = new HashMap<String, Map<String, Object>>();
        jdbc.queryForList("""
                SELECT v.job_id AS jobId,v.revision,v.draft_ms AS createdMs,v.decision,v.marks,v.feedback,v.experiments,v.note,
                       v.previous_marks AS previousMarks,v.reviewed_ms AS reviewedMs,u.name AS reviewer,v.draft,j.evaluator,j.evaluator_version
                FROM lab_evaluation_reviews v LEFT JOIN users u ON u.id=v.reviewer_id LEFT JOIN lab_evaluation_jobs j ON j.id=v.job_id
                WHERE v.work_id=:work AND v.student_id=:student
                """, params).forEach(row -> reviews.put((String) row.get("jobId"), row));
        var list = new ArrayList<Map<String, Object>>();
        for (Draft draft : unreviewed(params)) {
            JsonNode evaluation = evaluation(draft.jobId(), workId, student);
            if (evaluation != null) list.add(view(draft.jobId(), draft.createdMs(), draft.revision(), draft.evaluator(), evaluation));
        }
        reviews.forEach((job, row) -> {
            var view = view(job, ((Number) row.get("createdMs")).longValue(), ((Number) row.get("revision")).intValue(),
                    LabEvaluationService.evaluatorName(row.remove("evaluator"), row.remove("evaluator_version")), read((String) row.remove("draft")));
            if (row.get("experiments") != null) row.put("experiments", plain(read(row.get("experiments").toString())));
            view.put("review", row);
            list.add(view);
        });
        list.sort(Comparator.comparing((Map<String, Object> view) -> (Long) view.get("createdMs")).reversed());
        if (!history.isEmpty()) {
            var latest = history.getFirst();
            result.put("handin", latest);
            // Only the newest draft of the newest hand-in can still be decided.
            for (int i = 0; i < list.size(); i++) {
                var view = list.get(i);
                boolean same = view.get("revision").equals(((Number) latest.get("revision")).intValue())
                        && (Long) view.get("createdMs") >= ((Number) latest.get("submitted")).longValue();
                view.put("state", view.containsKey("review") ? "DECIDED" : i == 0 && same ? "WAITING" : "OUTDATED");
            }
        }
        var held = held(params, history, list);
        addPages(params, list, held);
        result.put("drafts", list);
        result.put("held", held);
        result.put("canDecide", actor.getRole() == Role.TEACHER);
        result.put("evaluationReport", evaluationReport(workId, student));
        return result;
    }

    /** Why the newest evaluation of the newest hand-in made no report, if it asked for a person instead. */
    private Map<String, Object> held(MapSqlParameterSource params, List<Map<String, Object>> history, List<Map<String, Object>> drafts) {
        if (history.isEmpty()) return null;
        var row = jdbc.queryForList("""
                SELECT d.job_id AS jobId,j.created_ms AS createdMs,d.message,j.evaluator,j.evaluator_version
                FROM lab_evaluation_students d JOIN lab_evaluation_jobs j ON j.id=d.job_id
                WHERE d.work_id=:work AND d.student_id=:student AND d.state='NEEDS_REVIEW' AND d.revision=:revision
                ORDER BY j.created_ms DESC LIMIT 1
                """, params.addValue("revision", history.getFirst().get("revision"))).stream().findFirst().orElse(null);
        if (row == null || !drafts.isEmpty() && (Long) drafts.getFirst().get("createdMs") > ((Number) row.get("createdMs")).longValue()) return null;
        row.put("evaluator", LabEvaluationService.evaluatorName(row.get("evaluator"), row.remove("evaluator_version")));
        return row;
    }

    /** Which stored pages each result has. The pages themselves are large and are loaded one at a time. */
    private void addPages(MapSqlParameterSource params, List<Map<String, Object>> drafts, Map<String, Object> held) {
        var byJob = new HashMap<Object, Map<String, Object>>();
        drafts.forEach(view -> byJob.put(view.get("jobId"), view));
        if (held != null) byJob.put(held.get("jobId"), held);
        byJob.values().forEach(view -> view.put("pages", new ArrayList<String>()));
        if (!byJob.isEmpty()) jdbc.query("""
                SELECT job_id,report_html IS NOT NULL,student_html IS NOT NULL,transcript IS NOT NULL
                FROM lab_evaluation_artifacts WHERE job_id IN (:jobs) AND work_id=:work AND student_id=:student
                """, params.addValue("jobs", byJob.keySet()), row -> {
            @SuppressWarnings("unchecked") var pages = (List<String>) byJob.get(row.getString(1)).get("pages");
            if (row.getBoolean(2)) pages.add("faculty");
            if (row.getBoolean(3)) pages.add("student");
            if (row.getBoolean(4)) pages.add("ocr");
        });
    }

    /** One stored page of this student's work, whoever started the evaluation. */
    @Transactional(readOnly = true)
    public Map<String, Object> page(User actor, long workId, String studentId, String jobId, String view) {
        works.history(actor, workId, studentId); // refuses staff of other labs
        return jobs.storedPage(jobId, workId, AcademicScope.required(studentId, 32), view);
    }

    /** What evaluator v0 looked up and used for this student's work. */
    @Transactional(readOnly = true)
    public Map<String, Object> context(User actor, long workId, String studentId, String jobId) {
        works.history(actor, workId, studentId); // refuses staff of other labs
        return contexts.of(jobId, workId, AcademicScope.required(studentId, 32));
    }

    @Transactional
    public void decide(User actor, long workId, String studentId, Decision input) {
        if (actor.getRole() != Role.TEACHER) throw new AccessDeniedException("Only the teachers of this lab can decide about its marks.");
        var history = works.history(actor, workId, studentId); // refuses teachers of other labs
        String student = AcademicScope.required(studentId, 32);
        if (input == null || input.jobId() == null || !DECISIONS.contains(input.decision())) throw new IllegalArgumentException("Choose what to do with the draft.");
        if (history.isEmpty()) throw new ResourceNotFoundException("The submission of this draft no longer exists.");
        // Two decisions about the same work wait for each other here. Same order as a review: first the week, then the work.
        jdbc.queryForObject("SELECT id FROM academic_work WHERE id=:id FOR UPDATE", Map.of("id", workId), Long.class);
        var handin = jdbc.queryForMap("SELECT id,revision,submitted_ms,marks,feedback,review_version FROM academic_handins WHERE id=:id FOR UPDATE",
                Map.of("id", history.getFirst().get("id")));
        long handinId = ((Number) handin.get("id")).longValue();
        int revision = ((Number) handin.get("revision")).intValue();

        var params = new MapSqlParameterSource("work", workId).addValue("student", student).addValue("job", input.jobId());
        if (jdbc.queryForObject("SELECT COUNT(*) FROM lab_evaluation_reviews WHERE job_id=:job AND work_id=:work AND student_id=:student",
                params, Integer.class) > 0) {
            throw new ConflictException("This draft was already decided. Reopen it to see the decision.");
        }
        List<Draft> open = unreviewed(params);
        Draft draft = open.stream().filter(d -> d.jobId().equals(input.jobId())).findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("This draft was not found."));
        long newest = jdbc.queryForObject("SELECT COALESCE(MAX(draft_ms),0) FROM lab_evaluation_reviews WHERE handin_id=:id",
                Map.of("id", handinId), Long.class);
        if (draft.revision() != revision || draft.createdMs() < ((Number) handin.get("submitted_ms")).longValue()) {
            throw new ConflictException("The student submitted new work after this draft was made. It can no longer be used.");
        }
        if (draft != open.getFirst() || newest > draft.createdMs()) {
            throw new ConflictException("There is a newer draft for this submission. Reopen it to continue.");
        }
        JsonNode evaluation = evaluation(draft.jobId(), workId, student);
        if (evaluation == null) throw new ResourceNotFoundException("This draft has no result.");

        String note = clean(input.note(), 1000);
        boolean approved = "APPROVED".equals(input.decision());
        BigDecimal marks = null;
        String feedback = null;
        String experiments = null;
        if (approved) {
            if (input.version() == null) throw new IllegalArgumentException("Reopen the submission before you approve the draft.");
            marks = mark(input.marks(), "the final mark");
            experiments = write(checkExperiments(input.experiments(), evaluation, marks));
            feedback = clean(input.feedback(), 3000);
            if (!Boolean.TRUE.equals(input.confirmed()) && (handin.get("marks") != null || evaluationReport(workId, student) != null)) {
                throw new ConflictException("This work already has official marks. Confirm that you want to save these marks as well.");
            }
            works.review(actor, handinId, new AcademicWorkService.ReviewInput(feedback, marks, input.version()));
        } else if (note.isEmpty()) {
            throw new IllegalArgumentException("Write a short reason.");
        }
        try {
            jdbc.update("""
                    INSERT INTO lab_evaluation_reviews(job_id,work_id,student_id,handin_id,revision,draft_ms,decision,marks,feedback,
                        experiments,note,previous_marks,previous_feedback,draft,reviewer_id,reviewed_ms)
                    VALUES (:job,:work,:student,:handin,:revision,:draftMs,:decision,:marks,:feedback,:experiments,:note,
                        :oldMarks,:oldFeedback,:draft,:actor,:now)
                    """, params.addValue("handin", handinId).addValue("revision", revision).addValue("draftMs", draft.createdMs())
                    .addValue("decision", input.decision()).addValue("marks", marks).addValue("feedback", feedback)
                    .addValue("experiments", experiments).addValue("note", note)
                    .addValue("oldMarks", approved ? handin.get("marks") : null).addValue("oldFeedback", approved ? handin.get("feedback") : null)
                    .addValue("draft", evaluation.toString()).addValue("actor", actor.getId()).addValue("now", System.currentTimeMillis()));
        } catch (DuplicateKeyException e) {
            throw new ConflictException("This draft was already decided. Reopen it to see the decision.");
        }
        audit.done(switch (input.decision()) {
            case "APPROVED" -> "AI_DRAFT_APPROVED";
            case "REJECTED" -> "AI_DRAFT_REJECTED";
            default -> "AI_REEVALUATION_REQUESTED";
        }, "HANDIN", handinId, "work " + workId + ", revision " + revision
                + (approved ? ", marks from " + handin.get("marks") + " to " + marks : ""));
    }

    private List<Draft> unreviewed(MapSqlParameterSource params) {
        return jdbc.query("""
                SELECT d.job_id,d.revision,j.created_ms,j.evaluator,j.evaluator_version FROM lab_evaluation_students d JOIN lab_evaluation_jobs j ON j.id=d.job_id
                WHERE d.work_id=:work AND d.student_id=:student AND d.state='EVALUATED' AND d.revision IS NOT NULL
                  AND NOT EXISTS (SELECT 1 FROM lab_evaluation_reviews v WHERE v.job_id=d.job_id AND v.work_id=d.work_id AND v.student_id=d.student_id)
                ORDER BY j.created_ms DESC, d.job_id LIMIT 10
                """, params, (row, i) -> new Draft(row.getString(1), row.getLong(3), row.getInt(2),
                LabEvaluationService.evaluatorName(row.getString(4), row.getString(5))));
    }

    /** One student's result out of the job's document. */
    private JsonNode evaluation(String jobId, long workId, String student) {
        // A V3 report is saved before its job ends.
        var early = v3.results(jobId);
        String text = early.isEmpty() ? jdbc.queryForObject("SELECT result_json FROM lab_evaluation_jobs WHERE id=:id", Map.of("id", jobId), String.class) : null;
        if (text == null && early.isEmpty()) return null;
        for (JsonNode row : text == null ? mapper.<JsonNode>valueToTree(early) : read(text).path("results")) {
            if (row.path("workId").asLong() == workId && student.equals(row.path("studentId").asText())
                    && "DRAFT".equals(row.path("status").asText()) && row.path("evaluation").isObject()) return row.get("evaluation");
        }
        return null;
    }

    private Map<String, Object> view(String jobId, long createdMs, int revision, String evaluator, JsonNode evaluation) {
        var view = new LinkedHashMap<String, Object>();
        view.put("jobId", jobId);
        view.put("createdMs", createdMs);
        view.put("revision", revision);
        view.put("evaluator", evaluator);
        view.put("evaluation", plain(evaluation));
        return view;
    }

    private List<ExperimentReview> checkExperiments(List<ExperimentReview> reviewed, JsonNode evaluation, BigDecimal marks) {
        var expected = new LinkedHashSet<String>();
        evaluation.path("faculty_view").path("experiments").forEach(e -> expected.add(e.path("experiment_id").asText()));
        var result = new ArrayList<ExperimentReview>();
        for (var item : reviewed == null ? List.<ExperimentReview>of() : reviewed) {
            if (item == null || !expected.remove(item.id())) throw new IllegalArgumentException("The experiments do not match the draft.");
            result.add(new ExperimentReview(item.id(), mark(item.mark(), "the mark of " + item.id()), clean(item.feedback(), 2000)));
        }
        if (!expected.isEmpty()) throw new IllegalArgumentException("Enter a mark for every experiment.");
        // How several experiments make up the final mark is the teacher's decision; no formula is assumed.
        if (result.size() == 1 && result.getFirst().mark().compareTo(marks) != 0) {
            throw new IllegalArgumentException("The final mark must equal the mark of the only experiment.");
        }
        return result;
    }

    private static BigDecimal mark(BigDecimal value, String name) {
        if (value == null) throw new IllegalArgumentException("Enter " + name + ".");
        if (value.stripTrailingZeros().scale() > 2 || value.signum() < 0 || value.compareTo(MAXIMUM) > 0) {
            throw new IllegalArgumentException("Enter " + name + " as a number from 0 to 100 with up to two decimals.");
        }
        return value;
    }

    private static String clean(String text, int limit) {
        String value = text == null ? "" : text.strip();
        if (value.length() > limit) throw new IllegalArgumentException("Shorten the text to " + limit + " characters.");
        return value;
    }

    /** Marks of the same work in the older system, so that the teacher sees a conflict before approving. */
    private String evaluationReport(long workId, String student) {
        return jdbc.queryForList("""
                SELECT e.final_score FROM student_evaluations e JOIN academic_work w ON w.id=:work
                JOIN academic_labs l ON l.id=w.lab_id JOIN academic_sections s ON s.id=l.section_id
                WHERE e.student_id=:student AND e.week_number=w.week_number AND e.semester=s.semester
                  AND (e.course_id IS NULL OR e.course_id=l.course_id) AND %s=s.session_year
                ORDER BY e.course_id IS NULL, e.provider='gemini' DESC, e.id LIMIT 1
                """.formatted(EmailRecipients.SESSION.formatted("e")), Map.of("work", workId, "student", student), String.class)
                .stream().findFirst().orElse(null);
    }

    private Object plain(JsonNode node) {
        return mapper.convertValue(node, Object.class);
    }

    private JsonNode read(String text) {
        try { return mapper.readTree(text); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Cannot read the draft", e); }
    }

    private String write(Object value) {
        try { return mapper.writeValueAsString(value); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Cannot store the review", e); }
    }
}
