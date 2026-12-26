package com.selva.authportal.service;

import com.selva.authportal.model.User;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

import java.util.*;

/** Finds who a report belongs to, where it may be sent, and whether it was sent before. Addresses are never guessed. */
@Service
@RequiredArgsConstructor
public class EmailRecipients {

    // Batches of the old version have no stored term; the time they were made tells it.
    static final String SESSION = "COALESCE(%1$s.session_year, YEAR(%1$s.created_at + INTERVAL 330 MINUTE)"
            + " - IF(MONTH(%1$s.created_at + INTERVAL 330 MINUTE) < 6, 1, 0))";
    static final String SEMESTER = "COALESCE(%1$s.semester, IF(MONTH(%1$s.created_at + INTERVAL 330 MINUTE) BETWEEN 6 AND 11, 1, 2))";

    private final NamedParameterJdbcTemplate jdbc;
    private final TeacherAccessService access;
    private final OfficialMarks officialMarks;

    /** Which reports to look for. Null means any; week, session and semester are always needed. */
    public record Filter(String week, int sessionYear, int semester, Long courseId, String branch, String year,
                         String section, String studentId) {
    }

    /** A student as listed by the college for one term. */
    public record Person(String studentId, String name, String email, String branch, String year, String section) {
    }

    /** In conflict: the week has marks in both systems that may be for the same work. */
    public record Candidate(Person person, Long courseId, boolean hasReport, boolean sent, boolean conflict) {
    }

    /** Students with a report for this week and term. With a class filter, students who only submitted are listed too. */
    public List<Candidate> candidates(Filter filter, User actor) {
        boolean limited = actor != null && TeacherAccessService.isLimited(actor);
        Map<String, Set<Long>> allowed = limited
                ? access.students(actor.getId(), filter.sessionYear(), filter.semester(), filter.studentId()) : null;
        if (limited && allowed.isEmpty()) return List.of();

        var week = EvaluationService.normalizeWeek(filter.week());
        boolean byClass = filter.branch() != null || filter.year() != null || filter.section() != null;
        var params = new MapSqlParameterSource("week", week.displayName()).addValue("number", week.weekNumber())
                .addValue("session", filter.sessionYear()).addValue("semester", filter.semester())
                .addValue("course", filter.courseId())
                .addValue("student", filter.studentId() == null ? null : filter.studentId().trim());
        Map<String, Set<Long>> reports = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        Map<String, Set<Long>> submitted = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        collect("student_evaluations e", "e.week = :week", "e", params, reports);
        Map<String, Set<Long>> evaluated = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        reports.forEach((id, courses) -> evaluated.put(id, Set.copyOf(courses.stream().map(c -> c == null ? 0L : c).toList())));
        Map<String, Set<Long>> labs = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        // Without the subject filter: another subject's marks matter for a report that names no subject.
        officialMarks.labMarks(filter.sessionYear(), filter.semester(), null, week.weekNumber(), filter.studentId()).forEach(m -> {
            labs.computeIfAbsent(m.studentId(), key -> new HashSet<>()).add(m.courseId());
            if (filter.courseId() == null || filter.courseId().equals(m.courseId())) {
                reports.computeIfAbsent(m.studentId(), key -> new LinkedHashSet<>()).add(m.courseId());
            }
        });
        if (byClass) collect("submissions s", "s.week = :number", "s", params, submitted);

        Set<String> ids = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        ids.addAll(reports.keySet());
        ids.addAll(submitted.keySet());
        if (allowed != null) ids.retainAll(allowed.keySet());
        if (ids.isEmpty()) return List.of();

        Map<String, Person> people = people(ids, filter.sessionYear(), filter.semester());
        Map<String, Set<Long>> sent = sent(ids, week.displayName(), filter.sessionYear(), filter.semester(), people);
        List<Candidate> result = new ArrayList<>();
        for (String id : ids) {
            Person person = people.get(id);
            if (!matches(filter.branch(), person.branch()) || !matches(filter.year(), person.year())
                    || !matches(filter.section(), person.section())) continue;
            boolean hasReport = reports.containsKey(id);
            Set<Long> sentCourses = sent.getOrDefault(id, Set.of());
            for (Long course : hasReport ? reports.get(id) : Collections.singleton((Long) null)) {
                if (allowed != null && course != null && !allowed.get(id).contains(course)) continue;
                Set<Long> inReports = evaluated.getOrDefault(id, Set.of());
                Set<Long> inLabs = labs.getOrDefault(id, Set.of());
                boolean conflict = course == null ? hasReport && !inLabs.isEmpty()
                        : inLabs.contains(course) && (inReports.contains(course) || inReports.contains(0L));
                result.add(new Candidate(person, course, hasReport, hasReport && wasSent(sentCourses, course), conflict));
            }
        }
        return result;
    }

    private void collect(String table, String weekRule, String alias, MapSqlParameterSource params, Map<String, Set<Long>> into) {
        jdbc.query("SELECT DISTINCT UPPER(TRIM(" + alias + ".student_id)) AS student, " + alias + ".course_id AS course FROM "
                + table + " WHERE " + weekRule + " AND " + SEMESTER.formatted(alias) + " = :semester AND "
                + SESSION.formatted(alias) + " = :session"
                + " AND (:course IS NULL OR " + alias + ".course_id = :course)"
                + " AND (:student IS NULL OR " + alias + ".student_id = :student)", params, row -> {
            into.computeIfAbsent(row.getString("student"), key -> new LinkedHashSet<>()).add(row.getObject("course", Long.class));
        });
    }

    private static boolean matches(String wanted, String actual) {
        return wanted == null || (actual != null && wanted.trim().equalsIgnoreCase(actual.trim()));
    }

    /** An older record without a subject covers every subject of that week. */
    private static boolean wasSent(Set<Long> sentCourses, Long course) {
        return sentCourses.stream().anyMatch(done -> done == null || course == null || done.equals(course));
    }

    private Map<String, Set<Long>> sent(Collection<String> ids, String week, int sessionYear, int semester, Map<String, Person> people) {
        Map<String, Set<Long>> result = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        jdbc.query("""
                SELECT UPPER(r.student_id) AS student, r.email, COALESCE(r.course_id, b.course_id) AS course
                FROM email_batch_recipients r JOIN email_batches b ON b.id = r.batch_id
                WHERE r.student_id IN (:ids) AND b.week = :week AND b.kind = 'REPORT'
                  AND (r.status IN ('SENT', 'SENDING') OR (r.status = 'PENDING' AND r.claim_key IS NOT NULL))
                """ + " AND " + SESSION.formatted("b") + " = :session AND " + SEMESTER.formatted("b") + " = :semester",
                Map.of("ids", ids, "week", week, "session", sessionYear, "semester", semester), row -> {
            Person person = people.get(row.getString("student"));
            // A copy sent to somebody else is not a delivery to the student.
            if (person != null && person.email() != null && person.email().equalsIgnoreCase(row.getString("email"))) {
                result.computeIfAbsent(person.studentId(), key -> new HashSet<>()).add(row.getObject("course", Long.class));
            }
        });
        return result;
    }

    public boolean alreadySent(String studentId, String week, int sessionYear, int semester, Long courseId) {
        var people = people(List.of(studentId), sessionYear, semester);
        return wasSent(sent(List.of(studentId), week, sessionYear, semester, people).getOrDefault(studentId, Set.of()), courseId);
    }

    public Person person(String studentId) {
        String id = studentId.trim().toUpperCase(Locale.ROOT);
        return people(List.of(id), AcademicScope.currentSessionYear(), AcademicScope.currentSemester()).get(id);
    }

    /** Roster details first, then the student's own account. Unknown values stay null. */
    public Map<String, Person> people(Collection<String> studentIds, int sessionYear, int semester) {
        Map<String, Person> result = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        if (studentIds.isEmpty()) return result;
        jdbc.query("""
                SELECT UPPER(r.student_id) AS student, r.name, r.email, COALESCE(x.branch, r.branch) AS branch,
                       COALESCE(x.year_level, r.academic_year) AS year, COALESCE(x.section_name, r.section) AS section
                FROM student_roster r
                LEFT JOIN academic_enrollments e ON e.student_id = r.student_id AND e.session_year = :session AND e.semester = :semester
                LEFT JOIN academic_sections x ON x.id = e.section_id
                WHERE r.student_id IN (:ids)
                """, Map.of("ids", studentIds, "session", sessionYear, "semester", semester), row -> {
            result.put(row.getString("student"), new Person(row.getString("student"), row.getString("name"),
                    blankToNull(row.getString("email")), row.getString("branch"), row.getString("year"), row.getString("section")));
        });
        List<String> missing = studentIds.stream().filter(id -> !result.containsKey(id)).map(id -> id.toUpperCase(Locale.ROOT)).toList();
        if (!missing.isEmpty()) {
            jdbc.query("""
                    SELECT UPPER(SUBSTRING_INDEX(email, '@', 1)) AS student, name, email, branch, academic_year, section
                    FROM users WHERE role = 'STUDENT' AND UPPER(SUBSTRING_INDEX(email, '@', 1)) IN (:ids) ORDER BY id DESC
                    """, Map.of("ids", missing), row -> {
                result.put(row.getString("student"), new Person(row.getString("student"), row.getString("name"),
                        blankToNull(row.getString("email")), row.getString("branch"), row.getString("academic_year"),
                        row.getString("section")));
            });
            for (String id : missing) result.putIfAbsent(id, new Person(id, id, null, null, null, null));
        }
        return result;
    }

    public Map<Long, String> subjectNames(int sessionYear, int semester) {
        Map<Long, String> names = new HashMap<>();
        jdbc.query("SELECT id, lab_name FROM academic_lab_courses WHERE session_year = :session AND semester = :semester",
                Map.of("session", sessionYear, "semester", semester), row -> {
                    names.put(row.getLong("id"), row.getString("lab_name"));
                });
        return names;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /** Teachers may write to themselves and to students in their current classes; administrators to anyone. */
    public void requireAllowedAddress(User actor, String email) {
        if (!TeacherAccessService.isLimited(actor) || email.trim().equalsIgnoreCase(actor.getEmail())) return;
        Set<String> students = access.students(actor.getId(), AcademicScope.currentSessionYear(),
                AcademicScope.currentSemester(), null).keySet();
        boolean own = people(students, AcademicScope.currentSessionYear(), AcademicScope.currentSemester()).values().stream()
                .anyMatch(person -> email.trim().equalsIgnoreCase(person.email()));
        if (!own) {
            throw new AccessDeniedException("You can only send email to yourself or to students in your own classes.");
        }
    }
}
