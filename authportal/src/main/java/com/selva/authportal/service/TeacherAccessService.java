package com.selva.authportal.service;

import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Decides which students and records a teacher may work with: only students enrolled in a section where the
 * teacher is assigned to a lab, in the same session and semester. No assignment means no access.
 */
@Service
@RequiredArgsConstructor
public class TeacherAccessService {

    // The roster tables use the database's default collation, which may differ from the older tables.
    private static final String ENROLLED_ID = "CONVERT(e.student_id USING utf8mb4) COLLATE utf8mb4_unicode_ci";

    private static final String CLASSES = """
             FROM academic_lab_faculty f
             JOIN academic_labs l ON l.id = f.lab_id
             JOIN academic_sections x ON x.id = l.section_id
             JOIN academic_enrollments e ON e.section_id = x.id AND e.session_year = x.session_year
                 AND e.semester = x.semester
            """;

    // Older submissions have no stored term, so the term they were created in (IST) is used.
    private static final String SUBMITTED = "(s.created_at + INTERVAL 330 MINUTE)";
    private static final String SUBMISSIONS = "SELECT DISTINCT s.id" + CLASSES
            + " JOIN submissions s ON s.student_id = " + ENROLLED_ID + """
                 AND (s.course_id IS NULL OR s.course_id = l.course_id)
                 AND x.semester = COALESCE(s.semester, IF(MONTH(%1$s) BETWEEN 6 AND 11, 1, 2))
                 AND x.session_year = COALESCE(s.session_year, YEAR(%1$s) - IF(MONTH(%1$s) < 6, 1, 0))
             WHERE f.faculty_id = :teacher
            """.formatted(SUBMITTED);

    private final NamedParameterJdbcTemplate jdbc;

    /** Administrators see everything, teachers only their classes, and nobody else gets staff access. */
    public static boolean isLimited(User actor) {
        if (actor == null || (actor.getRole() != Role.TEACHER && actor.getRole() != Role.ADMIN)) {
            throw new AccessDeniedException("Only teachers and administrators can open these records.");
        }
        return actor.getRole() == Role.TEACHER;
    }

    /** Student ID to the subjects this teacher teaches that student. A null term or student means any. */
    public Map<String, Set<Long>> students(Long teacherId, Integer sessionYear, Integer semester, String studentId) {
        Map<String, Set<Long>> result = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        jdbc.query("SELECT DISTINCT UPPER(e.student_id) AS student, l.course_id AS course" + CLASSES + """
                 WHERE f.faculty_id = :teacher
                   AND (:session IS NULL OR x.session_year = :session)
                   AND (:semester IS NULL OR x.semester = :semester)
                   AND (:student IS NULL OR e.student_id = :student)
                """, new MapSqlParameterSource("teacher", teacherId).addValue("session", sessionYear)
                .addValue("semester", semester)
                .addValue("student", studentId == null ? null : studentId.trim().toUpperCase(Locale.ROOT)), row -> {
            result.computeIfAbsent(row.getString("student").trim(), key -> new HashSet<>()).add(row.getLong("course"));
        });
        return result;
    }

    /** Student ID to every subject the student has that term, whoever teaches it. A null student means all. */
    public Map<String, Set<Long>> enrolledSubjects(int sessionYear, int semester, String studentId) {
        Map<String, Set<Long>> result = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        jdbc.query("""
                SELECT DISTINCT UPPER(e.student_id) AS student, l.course_id AS course
                FROM academic_enrollments e
                JOIN academic_labs l ON l.section_id = e.section_id
                WHERE e.session_year = :session AND e.semester = :semester
                  AND (:student IS NULL OR e.student_id = :student)
                """, new MapSqlParameterSource("session", sessionYear).addValue("semester", semester)
                .addValue("student", studentId == null ? null : studentId.trim().toUpperCase(Locale.ROOT)), row -> {
            result.computeIfAbsent(row.getString("student").trim(), key -> new HashSet<>()).add(row.getLong("course"));
        });
        return result;
    }

    /** The subjects this teacher teaches the student; refuses when there are none. */
    public Set<Long> requireStudent(User teacher, String studentId, Integer sessionYear, Integer semester) {
        Set<Long> courses = students(teacher.getId(), sessionYear, semester, studentId)
                .getOrDefault(studentId.trim(), Set.of());
        if (courses.isEmpty()) {
            throw new AccessDeniedException("This student is not in a class assigned to you for this term.");
        }
        return courses;
    }

    public boolean teachesCourse(Long teacherId, Long courseId) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM academic_lab_faculty f JOIN academic_labs l ON l.id = f.lab_id
                WHERE f.faculty_id = :teacher AND l.course_id = :course
                """, Map.of("teacher", teacherId, "course", courseId), Integer.class) > 0;
    }

    /** All old-style submissions this teacher may open, optionally for one week. */
    public Set<Long> submissionIds(Long teacherId, Integer week) {
        return new HashSet<>(jdbc.queryForList(SUBMISSIONS + " AND (:week IS NULL OR s.week = :week)",
                new MapSqlParameterSource("teacher", teacherId).addValue("week", week), Long.class));
    }

    public boolean canOpenSubmission(User actor, Long submissionId) {
        return !isLimited(actor) || !openable(actor.getId(), List.of(submissionId)).isEmpty();
    }

    public Set<Long> openable(Long teacherId, Collection<Long> submissionIds) {
        if (submissionIds.isEmpty()) return Set.of();
        return new HashSet<>(jdbc.queryForList(SUBMISSIONS + " AND s.id IN (:ids)",
                Map.of("teacher", teacherId, "ids", submissionIds), Long.class));
    }
}
