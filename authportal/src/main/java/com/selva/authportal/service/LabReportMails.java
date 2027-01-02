package com.selva.authportal.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.selva.authportal.exception.ResourceNotFoundException;
import com.selva.authportal.model.User;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.*;

/**
 * The student reports of the AI evaluations as emails: which classes and weeks have some, who can get one now, and what
 * was sent before. Teachers only reach their own labs. Nothing here makes marks official.
 */
@Service
@RequiredArgsConstructor
public class LabReportMails {

    /** The report format of these batches, so that a repetition or a restart sends the same kind of report. */
    static final String FORMAT = "student";

    /** ready: students with a report that can be sent. sent: how many of them have it already. */
    public record Week(long workId, int week, String title, int ready, int sent) {
    }

    public record LabClass(long labId, int sessionYear, int semester, String year, String branch, String section,
                           String subject, List<Week> weeks) {
    }

    /** problem: why no report can be sent, or null. mail: SENT, WAITING, FAILED or null. */
    public record Student(String studentId, String name, String email, String marks, boolean checked, long evaluatedMs,
                          String problem, String mail, String mailError, Long mailMs) {
    }

    public record WeekReports(long workId, int week, int sessionYear, int semester, long courseId, String subject, String branch,
                              String year, String section, List<Student> students) {
    }

    /** again: reports that were sent before may be sent once more. */
    public record Order(List<String> studentIds, String message, boolean again) {
    }

    /** The newest result of a student's newest submission. official: the marks that a teacher saved, or null. */
    record Report(long workId, int week, int sessionYear, int semester, long courseId, String subject, String studentId,
                  String jobId, long createdMs, boolean evaluated, boolean hasPage, String suggested, BigDecimal official,
                  String feedback, String decision) {

        String problem() {
            if (!evaluated) return "No report was made. A teacher must look at this work.";
            if (!hasPage) return "This older evaluation has no student report. Evaluate the work again.";
            if ("REJECTED".equals(decision)) return "A teacher rejected this report.";
            if ("REEVALUATE".equals(decision)) return "A teacher asked for a new evaluation.";
            return null;
        }

        String key() {
            return LabReportMails.key(studentId, "Week " + week, sessionYear, semester, courseId);
        }

        String marks() {
            return official == null ? suggested : OfficialMarks.score(official);
        }
    }

    private record Mail(String state, String error, Long sentMs) {
    }

    private static final String OWN = """
             (:teacher IS NULL OR EXISTS (SELECT 1 FROM academic_lab_faculty f WHERE f.lab_id = l.id AND f.faculty_id = :teacher))
            """;

    private final NamedParameterJdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final EmailRecipients recipients;

    /** Teachers see all their classes, also those without a report. Administrators see every class that has one. */
    public List<LabClass> classes(User actor) {
        var params = filter(actor);
        Map<String, Mail> mails = mails(null);
        Map<Long, int[]> counts = new HashMap<>();
        for (Report report : reports(params)) {
            if (report.problem() != null) continue;
            int[] count = counts.computeIfAbsent(report.workId(), key -> new int[2]);
            count[0]++;
            Mail mail = mails.get(report.key());
            if (mail != null && "SENT".equals(mail.state())) count[1]++;
        }
        Map<Long, LabClass> labs = new LinkedHashMap<>();
        jdbc.query("""
                SELECT l.id, s.session_year, s.semester, s.year_level, s.branch, s.section_name, c.lab_name,
                       w.id AS work, w.week_number, w.title
                FROM academic_labs l
                JOIN academic_sections s ON s.id = l.section_id
                JOIN academic_lab_courses c ON c.id = l.course_id
                LEFT JOIN academic_work w ON w.lab_id = l.id
                WHERE
                """ + OWN + " ORDER BY s.session_year DESC, s.semester DESC, s.year_level, s.branch, s.section_name, c.lab_name, w.week_number",
                params, row -> {
            LabClass lab = labs.get(row.getLong("id"));
            if (lab == null) {
                lab = new LabClass(row.getLong("id"), row.getInt("session_year"), row.getInt("semester"), row.getString("year_level"),
                        row.getString("branch"), row.getString("section_name"), row.getString("lab_name"), new ArrayList<>());
                labs.put(lab.labId(), lab);
            }
            int[] count = counts.get(row.getLong("work"));
            if (count != null) {
                lab.weeks().add(new Week(row.getLong("work"), row.getInt("week_number"), row.getString("title"), count[0], count[1]));
            }
        });
        boolean all = TeacherAccessService.isLimited(actor);
        return labs.values().stream().filter(lab -> all || !lab.weeks().isEmpty()).toList();
    }

    /** Every evaluated student of one week, with the state of the report and of its email. */
    public WeekReports students(User actor, long workId) {
        var params = filter(actor).addValue("work", workId);
        var found = jdbc.query("""
                SELECT w.week_number, s.session_year, s.semester, l.course_id, c.lab_name, s.branch, s.year_level, s.section_name
                FROM academic_work w
                JOIN academic_labs l ON l.id = w.lab_id
                JOIN academic_sections s ON s.id = l.section_id
                JOIN academic_lab_courses c ON c.id = l.course_id
                WHERE w.id = :work AND
                """ + OWN, params, (row, i) -> new WeekReports(workId, row.getInt(1), row.getInt(2), row.getInt(3), row.getLong(4),
                row.getString(5), row.getString(6), row.getString(7), row.getString(8), new ArrayList<>()));
        if (found.isEmpty()) throw new ResourceNotFoundException("This week was not found in your classes.");
        WeekReports week = found.getFirst();
        List<Report> reports = reports(params);
        var people = recipients.people(reports.stream().map(Report::studentId).toList(), week.sessionYear(), week.semester());
        Map<String, Mail> mails = mails(reports.stream().map(Report::studentId).toList());
        for (Report report : reports) {
            var person = people.get(report.studentId());
            Mail mail = mails.getOrDefault(report.key(), new Mail(null, null, null));
            String problem = report.problem();
            if (problem == null && person.email() == null) problem = "The student list has no email address for this student.";
            week.students().add(new Student(report.studentId(), person.name(), person.email(), report.marks(), report.official() != null,
                    report.createdMs(), problem, mail.state(), mail.error(), mail.sentMs()));
        }
        week.students().sort(Comparator.comparing(Student::studentId));
        return week;
    }

    /** The report that an email carries. Without an actor the rights were checked when the email was ordered. */
    Report report(User actor, String studentId, int week, int sessionYear, int semester, Long courseId) {
        var params = (actor == null ? new MapSqlParameterSource("teacher", null) : filter(actor))
                .addValue("student", studentId).addValue("week", week).addValue("session", sessionYear)
                .addValue("semester", semester).addValue("course", courseId);
        Report report = reports(params).stream().max(Comparator.comparing(Report::createdMs))
                .orElseThrow(() -> new ResourceNotFoundException("There is no report of this student for this week."));
        if (report.problem() != null) throw new ResourceNotFoundException(report.problem());
        return report;
    }

    String page(Report report) {
        return jdbc.queryForObject("SELECT student_html FROM lab_evaluation_artifacts WHERE job_id = :job AND work_id = :work AND student_id = :student",
                Map.of("job", report.jobId(), "work", report.workId(), "student", report.studentId()), String.class);
    }

    private static MapSqlParameterSource filter(User actor) {
        return new MapSqlParameterSource("teacher", TeacherAccessService.isLimited(actor) ? actor.getId() : null);
    }

    /** The same choice as on the page where a teacher decides: the newest submission, and a report before a held evaluation. */
    private List<Report> reports(MapSqlParameterSource params) {
        for (String name : List.of("work", "student", "week", "session", "semester", "course")) {
            if (!params.hasValue(name)) params.addValue(name, null);
        }
        Map<String, Report> newest = new LinkedHashMap<>();
        jdbc.query("""
                SELECT w.id AS work, w.week_number, s.session_year, s.semester, l.course_id, c.lab_name, UPPER(h.student_id) AS student,
                       d.job_id, j.created_ms, d.state, a.student_html IS NOT NULL AS has_page, d.marks, h.marks AS official, h.feedback,
                       (SELECT v.decision FROM lab_evaluation_reviews v WHERE v.handin_id = h.id AND v.draft_ms >= j.created_ms
                        ORDER BY v.draft_ms DESC LIMIT 1) AS decision
                FROM lab_evaluation_students d
                JOIN lab_evaluation_jobs j ON j.id = d.job_id
                JOIN academic_handins h ON h.work_id = d.work_id AND h.student_id = d.student_id AND h.revision = d.revision
                JOIN academic_work w ON w.id = h.work_id
                JOIN academic_labs l ON l.id = w.lab_id
                JOIN academic_sections s ON s.id = l.section_id
                JOIN academic_lab_courses c ON c.id = l.course_id
                LEFT JOIN lab_evaluation_artifacts a ON a.job_id = d.job_id AND a.work_id = d.work_id AND a.student_id = d.student_id
                WHERE d.state IN ('EVALUATED', 'NEEDS_REVIEW') AND j.created_ms >= h.submitted_ms
                  AND NOT EXISTS (SELECT 1 FROM academic_handins m WHERE m.work_id = h.work_id AND m.student_id = h.student_id AND m.revision > h.revision)
                  AND (:work IS NULL OR w.id = :work) AND (:student IS NULL OR h.student_id = :student)
                  AND (:week IS NULL OR w.week_number = :week) AND (:course IS NULL OR l.course_id = :course)
                  AND (:session IS NULL OR s.session_year = :session) AND (:semester IS NULL OR s.semester = :semester)
                  AND
                """ + OWN + " ORDER BY d.state = 'EVALUATED' DESC, j.created_ms DESC", params, row -> {
            newest.putIfAbsent(row.getLong("work") + "/" + row.getString("student"), new Report(row.getLong("work"), row.getInt("week_number"),
                    row.getInt("session_year"), row.getInt("semester"), row.getLong("course_id"), row.getString("lab_name"), row.getString("student"),
                    row.getString("job_id"), row.getLong("created_ms"), "EVALUATED".equals(row.getString("state")), row.getBoolean("has_page"),
                    suggested(row.getString("marks")), row.getBigDecimal("official"), row.getString("feedback"), row.getString("decision")));
        });
        return List.copyOf(newest.values());
    }

    /** The stored totals are a list with one number for each experiment. Several are never averaged. */
    private String suggested(String totals) {
        if (totals == null) return null;
        try {
            JsonNode list = mapper.readTree(totals);
            return list.size() == 1 && list.get(0).isNumber() ? OfficialMarks.score(list.get(0).decimalValue()) : null;
        } catch (JsonProcessingException e) {
            return null; // the report itself can still be sent
        }
    }

    /** The last email about each report. A failed repetition does not hide that the report arrived before. */
    private Map<String, Mail> mails(Collection<String> students) {
        Map<String, Mail> result = new HashMap<>();
        if (students != null && students.isEmpty()) return result;
        jdbc.query("""
                SELECT r.student_id, b.week, b.session_year, b.semester, COALESCE(r.course_id, b.course_id) AS course, r.status, r.error_message, r.sent_at
                FROM email_batch_recipients r JOIN email_batches b ON b.id = r.batch_id
                WHERE b.kind = 'REPORT' AND b.session_year IS NOT NULL AND COALESCE(r.course_id, b.course_id) IS NOT NULL
                  AND (r.status <> 'PENDING' OR r.claim_key IS NOT NULL)
                """ + (students == null ? "" : " AND r.student_id IN (:students)") + " ORDER BY r.id",
                new MapSqlParameterSource("students", students), row -> {
            String key = key(row.getString("student_id"), row.getString("week"), row.getInt("session_year"), row.getInt("semester"), row.getLong("course"));
            String state = switch (row.getString("status")) {
                case EmailDeliveries.SENT -> "SENT";
                case EmailDeliveries.FAILED -> "FAILED";
                default -> "WAITING";
            };
            Mail before = result.get(key);
            if ("FAILED".equals(state) && before != null && "SENT".equals(before.state())) return;
            var sent = row.getTimestamp("sent_at");
            result.put(key, new Mail(state, row.getString("error_message"), sent == null ? null : sent.getTime()));
        });
        return result;
    }

    private static String key(String student, String week, int sessionYear, int semester, long courseId) {
        return String.join("|", student.toUpperCase(Locale.ROOT), week, "" + sessionYear, "" + semester, "" + courseId);
    }
}
