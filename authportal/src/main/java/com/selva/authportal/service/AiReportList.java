package com.selva.authportal.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.*;

/** AI evaluations that still need a teacher, for the table of the teachers. They are never official marks. */
@Service
@RequiredArgsConstructor
public class AiReportList {

    static final String WAITING = "WAITING", HELD = "HELD";

    /** WAITING: a report to approve or reject. HELD: no report, a person has to look. The score is set only for a single experiment. */
    public record AiReport(String studentId, String week, Long courseId, String subject, long workId, String state, String score,
                           String evaluator, long createdMs) {
    }

    private final NamedParameterJdbcTemplate jdbc;
    private final ObjectMapper mapper;

    /** One term. Only the newest hand-in counts, as on the page where the teacher decides. A report goes before a held evaluation. */
    public List<AiReport> of(int sessionYear, int semester, Long courseId) {
        var newest = new LinkedHashMap<String, AiReport>();
        jdbc.query("""
                SELECT UPPER(h.student_id) AS student, w.week_number, l.course_id, c.lab_name, w.id AS work, d.state, d.marks,
                       j.evaluator, j.evaluator_version, j.created_ms
                FROM lab_evaluation_students d
                JOIN lab_evaluation_jobs j ON j.id = d.job_id
                JOIN academic_handins h ON h.work_id = d.work_id AND h.student_id = d.student_id AND h.revision = d.revision
                JOIN academic_work w ON w.id = h.work_id
                JOIN academic_labs l ON l.id = w.lab_id
                JOIN academic_sections s ON s.id = l.section_id
                JOIN academic_lab_courses c ON c.id = l.course_id
                WHERE s.session_year = :session AND s.semester = :semester AND (:course IS NULL OR l.course_id = :course)
                  AND j.created_ms >= h.submitted_ms
                  AND (d.state = 'EVALUATED' OR d.state = 'NEEDS_REVIEW' AND h.marks IS NULL)
                  AND NOT EXISTS (SELECT 1 FROM academic_handins m WHERE m.work_id = h.work_id AND m.student_id = h.student_id AND m.revision > h.revision)
                  AND NOT EXISTS (SELECT 1 FROM lab_evaluation_reviews v WHERE v.handin_id = h.id AND v.draft_ms >= j.created_ms)
                ORDER BY d.state = 'EVALUATED' DESC, j.created_ms DESC
                """, new MapSqlParameterSource("session", sessionYear).addValue("semester", semester).addValue("course", courseId), row -> {
            newest.putIfAbsent(row.getLong("work") + "/" + row.getString("student"),
                    new AiReport(row.getString("student"), "Week " + row.getInt("week_number"), row.getLong("course_id"), row.getString("lab_name"),
                            row.getLong("work"), "EVALUATED".equals(row.getString("state")) ? WAITING : HELD, score(row.getString("marks")),
                            LabEvaluationService.evaluatorName(row.getString("evaluator"), row.getString("evaluator_version")), row.getLong("created_ms")));
        });
        return List.copyOf(newest.values());
    }

    /** The stored totals are a list with one number for each experiment. Several are never averaged. */
    private String score(String totals) {
        if (totals == null) return null;
        try {
            JsonNode list = mapper.readTree(totals);
            return list.size() == 1 && list.get(0).isNumber() ? OfficialMarks.score(list.get(0).decimalValue()) : null;
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            return null; // the report itself is still listed
        }
    }
}
