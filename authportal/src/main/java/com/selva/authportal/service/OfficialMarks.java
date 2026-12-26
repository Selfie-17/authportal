package com.selva.authportal.service;

import com.selva.authportal.model.User;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.*;

/**
 * Marks come from two systems: evaluation reports (usually out of 10) and lab submissions (out of 100). Each work
 * keeps the system it was submitted in and its own scale; nothing is converted or averaged. When both systems have
 * marks for the same work, that is reported and never decided here.
 */
@Service
@RequiredArgsConstructor
public class OfficialMarks {

    static final String LAB = "LAB";

    /** The marks of a student's lab submission. They belong to one revision, which need not be the newest. */
    public record LabMark(String studentId, String week, int weekNumber, int sessionYear, int semester, Long courseId,
                          String subject, Long workId, Long handinId, int revision, boolean newerRevision, String score,
                          String feedback, String reviewedBy, Long reviewedMs, boolean conflict) {
        LabMark inConflict() {
            return new LabMark(studentId, week, weekNumber, sessionYear, semester, courseId, subject, workId, handinId,
                    revision, newerRevision, score, feedback, reviewedBy, reviewedMs, true);
        }
    }

    private final NamedParameterJdbcTemplate jdbc;

    /** The newest marks of every lab submission of one term. A null subject, week or student means any. */
    public List<LabMark> labMarks(int sessionYear, int semester, Long courseId, Integer week, String studentId) {
        return jdbc.query("""
                SELECT h.id, UPPER(h.student_id) AS student, w.week_number, l.course_id, c.lab_name, w.id AS work, h.revision,
                       x.newest > h.revision AS newer, h.marks, h.feedback, u.name AS reviewer, h.reviewed_ms
                FROM (SELECT o.work_id, o.student_id, MAX(IF(o.marks IS NULL, NULL, o.revision)) AS marked, MAX(o.revision) AS newest
                      FROM academic_handins o WHERE (:student IS NULL OR o.student_id = :student)
                      GROUP BY o.work_id, o.student_id) x
                JOIN academic_handins h ON h.work_id = x.work_id AND h.student_id = x.student_id AND h.revision = x.marked
                JOIN academic_work w ON w.id = h.work_id
                JOIN academic_labs l ON l.id = w.lab_id
                JOIN academic_sections s ON s.id = l.section_id
                JOIN academic_lab_courses c ON c.id = l.course_id
                LEFT JOIN users u ON u.id = h.reviewed_by
                WHERE s.session_year = :session AND s.semester = :semester
                  AND (:course IS NULL OR l.course_id = :course) AND (:week IS NULL OR w.week_number = :week)
                ORDER BY h.student_id, w.week_number, c.lab_name, h.id
                """, new MapSqlParameterSource("session", sessionYear).addValue("semester", semester)
                .addValue("course", courseId).addValue("week", week)
                .addValue("student", studentId == null ? null : studentId.trim().toUpperCase(Locale.ROOT)), (row, i) ->
                new LabMark(row.getString("student"), "Week " + row.getInt("week_number"), row.getInt("week_number"),
                        sessionYear, semester, row.getLong("course_id"), row.getString("lab_name"), row.getLong("work"),
                        row.getLong("id"), row.getInt("revision"), row.getBoolean("newer"), score(row.getBigDecimal("marks")),
                        row.getString("feedback"), row.getString("reviewer"), row.getObject("reviewed_ms", Long.class), false));
    }

    static String score(BigDecimal marks) {
        BigDecimal plain = marks.stripTrailingZeros();
        return (plain.scale() < 0 ? plain.setScale(0) : plain).toPlainString() + " / 100";
    }

    /** A report that names no subject may describe the same work, so that is reported as well. */
    static boolean mayBeSameWork(Long evaluationCourse, Long labCourse) {
        return evaluationCourse == null || evaluationCourse.equals(labCourse);
    }

    /** One line of the student's own list. The lab score is set only when both systems have marks for the week. */
    public record StudentReport(int sessionYear, int semester, String week, String subject, String score, String feedback,
                                String labScore) {
    }

    /** The student's evaluation reports that a teacher has reviewed. Drafts and unreviewed AI results are left out. */
    public List<StudentReport> reviewedReports(User student) {
        String session = EmailRecipients.SESSION.formatted("e");
        record Row(StudentReport report, String studentId, Long courseId, int weekNumber) {
        }
        Map<List<Object>, Row> rows = new LinkedHashMap<>();
        jdbc.query("SELECT UPPER(e.student_id) AS student, " + session + " AS session_year, e.semester, e.week, e.week_number,"
                + " e.course_id, c.lab_name, e.final_score, f.feedback_text"
                + " FROM student_roster r JOIN student_evaluations e"
                + "   ON e.student_id = CONVERT(r.student_id USING utf8mb4) COLLATE utf8mb4_unicode_ci"
                + " JOIN teacher_feedbacks f ON f.student_id = e.student_id AND f.week = e.week AND f.semester = e.semester"
                + "   AND f.course_key = e.course_key AND " + EmailRecipients.SESSION.formatted("f") + " = " + session
                + " LEFT JOIN academic_lab_courses c ON c.id = e.course_id"
                + " WHERE r.email = :email AND f.reviewed"
                // The same record that the report page and the emails use when no AI model is chosen.
                + " ORDER BY session_year DESC, e.semester DESC, e.week_number, c.lab_name, e.session_year IS NULL,"
                + "   e.provider = 'gemini' DESC, e.id", Map.of("email", student.getEmail()), row -> {
            Long course = row.getObject("course_id", Long.class);
            var report = new StudentReport(row.getInt("session_year"), row.getInt("semester"), row.getString("week"),
                    row.getString("lab_name"), row.getString("final_score"), row.getString("feedback_text"), null);
            rows.putIfAbsent(Arrays.asList(report.sessionYear(), report.semester(), report.week(), course),
                    new Row(report, row.getString("student"), course, row.getInt("week_number")));
        });
        Map<String, List<LabMark>> labs = new HashMap<>();
        return rows.values().stream().map(row -> {
            StudentReport r = row.report();
            String other = labs.computeIfAbsent(r.sessionYear() + "/" + r.semester(),
                            term -> labMarks(r.sessionYear(), r.semester(), null, null, row.studentId())).stream()
                    .filter(lab -> lab.weekNumber() == row.weekNumber() && mayBeSameWork(row.courseId(), lab.courseId()))
                    .map(LabMark::score).findFirst().orElse(null);
            return other == null ? r : new StudentReport(r.sessionYear(), r.semester(), r.week(), r.subject(), r.score(),
                    r.feedback(), other);
        }).toList();
    }
}
