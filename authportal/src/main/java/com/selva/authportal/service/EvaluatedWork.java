package com.selva.authportal.service;

import com.selva.authportal.exception.ConflictException;
import com.selva.authportal.model.Submission;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/** Protects old-style submissions that already have marks or a teacher's review. */
@Component
@RequiredArgsConstructor
public class EvaluatedWork {

    /** A condition that is true when marks or a review exist for the work described by these SQL expressions. */
    static String condition(String student, String week, String semester, String course, String session) {
        String sameWork = """
                 WHERE r.student_id = %s AND r.week = CONCAT('Week ', %s) AND r.semester = %s
                   AND (r.course_id IS NULL OR %4$s IS NULL OR r.course_id = %4$s)
                   AND COALESCE(r.session_year, YEAR(r.created_at + INTERVAL 330 MINUTE)
                       - IF(MONTH(r.created_at + INTERVAL 330 MINUTE) < 6, 1, 0)) = %5$s
                """.formatted(student, week, semester, course, session);
        return "(EXISTS (SELECT 1 FROM student_evaluations r" + sameWork
                + ") OR EXISTS (SELECT 1 FROM teacher_feedbacks r" + sameWork + " AND r.reviewed))";
    }

    private final NamedParameterJdbcTemplate jdbc;

    public boolean exists(Submission s) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT " + condition(":student", ":week", ":semester", ":course", ":session"),
                new MapSqlParameterSource("student", s.getStudentId()).addValue("week", s.getWeek())
                        .addValue("semester", s.effectiveSemester()).addValue("session", s.effectiveSessionYear())
                        .addValue("course", s.getCourseId()), Boolean.class));
    }

    public void requireNotEvaluated(Submission s, String action) {
        if (exists(s)) {
            throw new ConflictException("This submission has already been evaluated, so it cannot be " + action
                    + ". A teacher must first withdraw the review and the evaluation report.");
        }
    }
}
