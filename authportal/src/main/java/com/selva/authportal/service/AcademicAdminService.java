package com.selva.authportal.service;

import com.selva.authportal.exception.ResourceNotFoundException;
import com.selva.authportal.exception.ConflictException;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class AcademicAdminService {
    private static final String SCOPE = "s.session_year=:session AND s.semester=:semester AND s.branch=:branch";
    private final NamedParameterJdbcTemplate jdbc;
    private final EmailRoleResolver emailRoles;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private AuditService audit;

    public record LabInput(String year, String section, String labName) {}
    public record LabAssignment(long courseId, List<Long> sectionIds, List<Long> facultyIds) {}
    public record EnrollmentInput(String studentId, String year, String section) {}
    public record ImportRow(int row, String studentId, String name, String email, String branch, String year,
                            String section, String action, String error) {}
    public record Preview(List<ImportRow> rows, long additions, long updates, long unchanged,
                          long invalid, String fingerprint, String sheet, String sessionWarning) {}
    private record RosterState(int version, String name, String email, String branch, String year, String section,
                               String rosterBranch, String rosterYear, String rosterSection) {
        boolean matchesRoster(ImportRow row) {
            return rosterBranch.equals(row.branch()) && rosterYear.equals(row.year()) && rosterSection.equals(row.section());
        }
    }
    private record ImportPlan(Preview preview, Map<String, RosterState> previous) {}
    private record ImportSection(AcademicScope scope, String year, String section) {}

    public record ImportTarget(int sessionYear, int semester, String branch, boolean strictBranch) {
        public ImportTarget(int sessionYear, int semester, String branch) {
            this(sessionYear, semester, branch, true);
        }

        public ImportTarget {
            if (sessionYear < 2000 || sessionYear > 2100 || semester < 1 || semester > 2) {
                throw new IllegalArgumentException("Choose a valid academic session and semester.");
            }
            if (!branch.isBlank()) branch = new AcademicScope(sessionYear, semester, branch).branch();
        }

        boolean current() {
            return sessionYear == AcademicScope.currentSessionYear() && semester == AcademicScope.currentSemester();
        }
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> activeBranches() {
        var rows = jdbc.queryForList("""
                SELECT branch, COUNT(*) AS students FROM (
                    SELECT CONVERT(s.branch USING utf8mb4) COLLATE utf8mb4_0900_ai_ci AS branch,
                           CONVERT(e.student_id USING utf8mb4) COLLATE utf8mb4_0900_ai_ci AS student_id
                    FROM academic_sections s
                    JOIN academic_enrollments e ON e.section_id = s.id
                    WHERE s.branch IS NOT NULL AND TRIM(s.branch) <> ''
                    UNION
                    SELECT CONVERT(r.branch USING utf8mb4) COLLATE utf8mb4_0900_ai_ci AS branch,
                           CONVERT(r.student_id USING utf8mb4) COLLATE utf8mb4_0900_ai_ci AS student_id
                    FROM student_roster r
                    WHERE r.branch IS NOT NULL AND TRIM(r.branch) <> ''
                    UNION
                    SELECT CONVERT(u.branch USING utf8mb4) COLLATE utf8mb4_0900_ai_ci AS branch,
                           CONVERT(UPPER(TRIM(SUBSTRING(u.email, 1, LOCATE('@', u.email) - 1))) USING utf8mb4) COLLATE utf8mb4_0900_ai_ci AS student_id
                    FROM users u
                    WHERE u.role = 'STUDENT' AND u.branch IS NOT NULL AND TRIM(u.email) <> '' AND LOCATE('@', u.email) > 1
                ) active_students
                GROUP BY branch
                """, Map.of());
        var counts = new java.util.TreeMap<String, Long>();
        for (var row : rows) {
            String raw = String.valueOf(row.get("branch")).trim();
            String normalized;
            try {
                normalized = new AcademicScope(AcademicScope.currentSessionYear(), AcademicScope.currentSemester(), raw).branch();
            } catch (IllegalArgumentException ignored) {
                normalized = raw.toUpperCase(Locale.ROOT);
            }
            long count = ((Number) row.get("students")).longValue();
            if (count > 0) {
                counts.merge(normalized, count, Long::sum);
            }
        }
        return counts.entrySet().stream()
                .<Map<String, Object>>map(e -> Map.of("branch", e.getKey(), "students", e.getValue()))
                .toList();
    }

    @Transactional(readOnly = true)
    public Map<String, Object> overview(AcademicScope scope, boolean includeWeeks) {
        var cohort = jdbc.queryForList("""
                SELECT s.id, s.year_level AS year, s.section_name AS section,
                  COUNT(e.student_id) AS students, COUNT(u.id) AS registered
                FROM academic_sections s LEFT JOIN academic_enrollments e ON e.section_id=s.id
                LEFT JOIN student_roster r ON r.student_id=e.student_id
                LEFT JOIN users u ON u.email=CONVERT(r.email USING utf8mb4) COLLATE utf8mb4_unicode_ci AND u.role='STUDENT'
                WHERE %s GROUP BY s.id,s.year_level,s.section_name ORDER BY s.year_level,s.section_name
                """.formatted(SCOPE), scope.params());
        var labs = jdbc.queryForList("""
                SELECT l.id,l.course_id AS courseId,l.section_id AS sectionId,c.lab_name AS name,
                  s.year_level AS year,s.section_name AS section
                FROM academic_labs l JOIN academic_sections s ON s.id=l.section_id
                JOIN academic_lab_courses c ON c.id=l.course_id
                WHERE %s ORDER BY c.lab_name,s.year_level,s.section_name
                """.formatted(SCOPE), scope.params());
        var facultyByLab = new HashMap<Object, List<Map<String, Object>>>();
        if (!labs.isEmpty()) {
            var assignments = jdbc.queryForList("""
                    SELECT f.lab_id AS labId,u.id,u.name,u.email,u.enabled,u.role
                    FROM academic_lab_faculty f JOIN users u ON u.id=f.faculty_id
                    WHERE f.lab_id IN (:labIds) ORDER BY u.name,u.id
                    """, Map.of("labIds", labs.stream().map(lab -> lab.get("id")).toList()));
            for (var faculty : assignments) {
                facultyByLab.computeIfAbsent(faculty.get("labId"), id -> new ArrayList<>()).add(faculty);
            }
        }
        labs.forEach(lab -> lab.put("faculty", facultyByLab.getOrDefault(lab.get("id"), List.of())));
        var courses = jdbc.queryForList("""
                SELECT id,lab_name AS name FROM academic_lab_courses
                WHERE session_year=:session AND semester=:semester AND branch=:branch
                ORDER BY lab_name,id
                """, scope.params());
        var params = new HashMap<>(scope.params());
        params.put("now", System.currentTimeMillis());
        var weeks = includeWeeks ? jdbc.queryForList("""
                WITH scoped_work AS (
                    SELECT w.id,l.id AS labId,c.lab_name AS lab,s.year_level AS year,s.section_name AS section,
                           w.week_number AS week,w.title,w.deadline_ms AS deadline
                    FROM academic_sections s JOIN academic_labs l ON l.section_id=s.id
                    JOIN academic_lab_courses c ON c.id=l.course_id JOIN academic_work w ON w.lab_id=l.id
                    WHERE %s AND w.published_ms IS NOT NULL
                ), latest AS (
                    SELECT h.work_id,h.student_id,MAX(h.revision) AS revision
                    FROM scoped_work w JOIN academic_handins h ON h.work_id=w.id
                    GROUP BY h.work_id,h.student_id
                )
                SELECT w.id,w.labId,w.lab,w.year,w.section,w.week,w.title,w.deadline,
                  COUNT(a.student_id) AS assigned,COUNT(h.id) AS submitted,
                  COUNT(CASE WHEN w.deadline<:now AND h.id IS NULL THEN a.student_id END) AS missing,
                  COUNT(h.marks) AS graded,ROUND(AVG(h.marks),2) AS averageMarks
                FROM scoped_work w
                LEFT JOIN academic_work_audience a ON a.work_id=w.id AND %s
                LEFT JOIN latest x ON x.work_id=a.work_id AND x.student_id=a.student_id
                LEFT JOIN academic_handins h ON h.work_id=x.work_id AND h.student_id=x.student_id AND h.revision=x.revision
                GROUP BY w.id,w.labId,w.lab,w.year,w.section,w.week,w.title,w.deadline
                ORDER BY w.year,w.section,w.lab,w.week
                """.formatted(SCOPE, AcademicWorkService.STILL_ASSIGNED.replace("w.lab_id", "w.labId")), params) : List.of();
        var activeYears = cohort.stream()
                .filter(c -> ((Number) c.getOrDefault("students", 0)).longValue() > 0)
                .map(c -> String.valueOf(c.get("year")))
                .distinct()
                .toList();
        return Map.of("years", scope.years(), "activeYears", activeYears, "sections", cohort, "courses", courses, "labs", labs, "weeks", weeks);
    }

    public List<Map<String, Object>> students(AcademicScope scope, Long sectionId) {
        var params = new HashMap<>(scope.params());
        params.put("sectionId", sectionId);
        return jdbc.queryForList("""
                SELECT r.student_id AS studentId,r.name,r.email,s.year_level AS year,
                  s.section_name AS section,CASE WHEN u.id IS NULL THEN 0 ELSE 1 END AS registered
                FROM academic_sections s JOIN academic_enrollments e ON e.section_id=s.id
                JOIN student_roster r ON r.student_id=e.student_id
                LEFT JOIN users u ON u.email=CONVERT(r.email USING utf8mb4) COLLATE utf8mb4_unicode_ci AND u.role='STUDENT'
                WHERE %s%s ORDER BY s.year_level,s.section_name,r.student_id
                """.formatted(SCOPE, sectionId == null ? "" : " AND s.id=:sectionId"), params);
    }

    public List<Map<String, Object>> faculty() {
        return jdbc.queryForList("SELECT id,name,email FROM users WHERE role='TEACHER' AND enabled=TRUE ORDER BY name,id", Map.of());
    }

    @Transactional
    public void createLab(AcademicScope scope, LabInput input) {
        long section = sectionId(scope, scope.year(input.year()), AcademicScope.code(input.section(), 50));
        var params = courseParams(scope, input.labName());
        jdbc.update(INSERT_COURSE + " ON DUPLICATE KEY UPDATE id=academic_lab_courses.id", params);
        long course = jdbc.queryForObject("""
                SELECT id FROM academic_lab_courses WHERE session_year=:session AND semester=:semester
                  AND branch=:branch AND lab_name=:name
                """, params, Long.class);
        try {
            jdbc.update("INSERT INTO academic_labs(section_id,course_id) VALUES (:section,:course)",
                    Map.of("section", section, "course", course));
            Long labId = jdbc.queryForObject(
                    "SELECT id FROM academic_labs WHERE section_id=:section AND course_id=:course",
                    Map.of("section", section, "course", course),
                    Long.class
            );
            if (labId != null) {
                jdbc.update(SEED_DEFAULT_WEEKS_BY_LAB, Map.of("lab", labId));
            }
        } catch (DuplicateKeyException e) {
            throw new ConflictException("This lab already exists for the selected section.");
        }
    }

    private static final String SEED_DEFAULT_WEEKS_BY_LAB = """
            INSERT IGNORE INTO academic_work(
                lab_id,week_number,title,instructions,require_code,require_pdf,allow_late,deadline_ms,published_ms
            )
            SELECT l.id,seq.w,'','',TRUE,TRUE,TRUE,NULL,NULL
            FROM academic_labs l
            CROSS JOIN (
                SELECT 1 AS w UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4
                UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8
                UNION ALL SELECT 9 UNION ALL SELECT 10 UNION ALL SELECT 11 UNION ALL SELECT 12
            ) seq
            WHERE l.id=:lab AND NOT EXISTS (SELECT 1 FROM academic_work w WHERE w.lab_id=l.id)
            """;

    private static final String INSERT_COURSE = """
            INSERT INTO academic_lab_courses(session_year,semester,branch,lab_name)
            VALUES (:session,:semester,:branch,:name)
            """;

    private Map<String, Object> courseParams(AcademicScope scope, String name) {
        var params = new HashMap<>(scope.params());
        params.put("name", AcademicScope.required(name, 120));
        return params;
    }

    @Transactional
    public void createCourse(AcademicScope scope, String name) {
        try {
            jdbc.update(INSERT_COURSE, courseParams(scope, name));
        } catch (DuplicateKeyException e) {
            throw new ConflictException("This lab course already exists for the selected branch and semester.");
        }
    }

    /**
     * Changes only the name that people read. Labs, submissions and evaluations belong to the subject by its id.
     * Administrators may rename every subject, teachers only one that they teach.
     */
    @Transactional
    public void renameCourse(User actor, long courseId, String newName) {
        var params = new HashMap<String, Object>(Map.of("course", courseId, "actor", actor.getId()));
        var course = jdbc.queryForList("SELECT lab_name,evaluator_profile FROM academic_lab_courses WHERE id=:course FOR UPDATE", params)
                .stream().findFirst().orElseThrow(() -> new ResourceNotFoundException("This subject no longer exists."));
        if (actor.getRole() != Role.ADMIN && (actor.getRole() != Role.TEACHER || jdbc.queryForObject("""
                SELECT COUNT(*) FROM academic_lab_faculty f JOIN academic_labs l ON l.id=f.lab_id
                WHERE l.course_id=:course AND f.faculty_id=:actor
                """, params, Integer.class) == 0)) {
            throw new AccessDeniedException("You can only rename a subject that you teach.");
        }
        String old = (String) course.get("lab_name"), name = AcademicScope.required(newName, 120);
        if (name.equals(old)) return;
        String code = AiExportService.extractOfficialCourseCode(old);
        if (code != null && !code.equals(AiExportService.extractOfficialCourseCode(name))) {
            throw new IllegalArgumentException("Keep the subject code (" + code + ") at the end of the name.");
        }
        // The evaluator's profile was chosen for the old name, so it is kept with the subject from now on.
        var profile = EvaluatorV2Profiles.of(course.get("evaluator_profile"), old);
        params.put("name", name);
        params.put("profile", profile == null ? null : profile.key());
        try {
            jdbc.update("UPDATE academic_lab_courses SET lab_name=:name,evaluator_profile=:profile WHERE id=:course", params);
        } catch (DuplicateKeyException e) {
            throw new ConflictException("Another subject of this branch and semester already has this name.");
        }
        record("LAB_COURSE_RENAMED", "LAB_COURSE", courseId, "from " + old + " to " + name);
    }

    @Transactional
    public void assignCourse(AcademicScope scope, LabAssignment input) {
        var sections = selection(input.sectionIds(), "sections");
        var faculty = selection(input.facultyIds(), "faculty");
        if (sections.isEmpty()) throw new IllegalArgumentException("Choose at least one section.");
        var params = new HashMap<>(scope.params());
        params.put("course", input.courseId());
        params.put("sections", sections);
        params.put("faculty", faculty);
        if (jdbc.queryForList("""
                SELECT id FROM academic_lab_courses WHERE id=:course AND session_year=:session AND semester=:semester
                  AND branch=:branch FOR UPDATE
                """, params, Long.class).isEmpty()) {
            throw new ResourceNotFoundException("Choose an available lab course for this semester.");
        }
        var enrolledSections = jdbc.queryForList("""
                SELECT s.id FROM academic_sections s WHERE %s AND s.id IN (:sections)
                  AND EXISTS (SELECT 1 FROM academic_enrollments e WHERE e.section_id=s.id)
                ORDER BY s.id FOR UPDATE
                """.formatted(SCOPE), params, Long.class);
        if (enrolledSections.size() != sections.size()) {
            throw new IllegalArgumentException("Choose sections with students in the selected branch and semester.");
        }
        validateFaculty(faculty);
        jdbc.update("""
                INSERT INTO academic_labs(section_id,course_id)
                SELECT s.id,:course FROM academic_sections s WHERE s.id IN (:sections) ORDER BY s.id
                ON DUPLICATE KEY UPDATE course_id=academic_labs.course_id
                """, params);
        jdbc.update("""
                INSERT IGNORE INTO academic_work(
                    lab_id,week_number,title,instructions,require_code,require_pdf,allow_late,deadline_ms,published_ms
                )
                SELECT l.id,seq.w,'','',TRUE,TRUE,TRUE,NULL,NULL
                FROM academic_labs l
                CROSS JOIN (
                    SELECT 1 AS w UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4
                    UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8
                    UNION ALL SELECT 9 UNION ALL SELECT 10 UNION ALL SELECT 11 UNION ALL SELECT 12
                ) seq
                WHERE l.course_id=:course AND l.section_id IN (:sections)
                  AND NOT EXISTS (SELECT 1 FROM academic_work w WHERE w.lab_id=l.id)
                """, params);
        if (!faculty.isEmpty()) {
            jdbc.update("""
                    INSERT INTO academic_lab_faculty(lab_id,faculty_id)
                    SELECT l.id,u.id FROM academic_labs l CROSS JOIN users u
                    WHERE l.course_id=:course AND l.section_id IN (:sections) AND u.id IN (:faculty)
                    ORDER BY l.id,u.id
                    ON DUPLICATE KEY UPDATE faculty_id=academic_lab_faculty.faculty_id
                    """, params);
        }
        record("LAB_COURSE_ASSIGNED", "LAB_COURSE", input.courseId(), "sections " + sections + ", faculty " + faculty);
    }

    @Transactional
    public void assign(long labId, List<Long> input, List<Long> expected) {
        var faculty = selection(input, "faculty");
        var lab = Map.of("lab", labId);
        if (jdbc.queryForList("SELECT id FROM academic_labs WHERE id=:lab FOR UPDATE", lab, Long.class).isEmpty()) {
            throw new ResourceNotFoundException("Lab assignment was not found.");
        }
        var previous = jdbc.queryForList("SELECT faculty_id FROM academic_lab_faculty WHERE lab_id=:lab ORDER BY faculty_id",
                lab, Long.class);
        if (expected != null && !previous.equals(selection(expected, "faculty"))) {
            throw new ConflictException("Faculty assignments changed. Refresh and try again.");
        }
        var added = faculty.stream().filter(id -> !previous.contains(id)).toList();
        validateFaculty(added);
        var removed = previous.stream().filter(id -> !faculty.contains(id)).toList();
        if (!removed.isEmpty()) {
            jdbc.update("DELETE FROM academic_lab_faculty WHERE lab_id=:lab AND faculty_id IN (:faculty)",
                    Map.of("lab", labId, "faculty", removed));
        }
        if (!added.isEmpty()) {
            jdbc.update("""
                    INSERT INTO academic_lab_faculty(lab_id,faculty_id) SELECT :lab,id FROM users WHERE id IN (:faculty)
                    """, Map.of("lab", labId, "faculty", added));
            jdbc.update(SEED_DEFAULT_WEEKS_BY_LAB, lab);
        }
        record("LAB_FACULTY_CHANGED", "LAB", labId, "added " + added + ", removed " + removed);
    }

    private void record(String action, String type, Object id, String details) {
        if (audit != null) audit.done(action, type, id, details);
    }

    private List<Long> selection(List<Long> ids, String label) {
        if (ids == null || ids.size() > 100 || ids.stream().anyMatch(id -> id == null || id <= 0)) {
            throw new IllegalArgumentException("Choose up to 100 valid " + label + ".");
        }
        return ids.stream().distinct().sorted().toList();
    }

    private void validateFaculty(List<Long> ids) {
        if (!ids.isEmpty() && jdbc.queryForList("""
                SELECT id FROM users WHERE id IN (:ids) AND role='TEACHER' AND enabled=TRUE
                ORDER BY id FOR SHARE
                """, Map.of("ids", ids), Long.class).size() != ids.size()) {
            throw new IllegalArgumentException("Choose active faculty members.");
        }
    }

    @Transactional
    public void enrollExisting(AcademicScope scope, EnrollmentInput input) {
        String id = AcademicScope.code(input.studentId(), 32);
        if (jdbc.queryForList("SELECT student_id FROM student_roster WHERE student_id=:id FOR UPDATE", Map.of("id", id)).isEmpty()) {
            throw new ResourceNotFoundException("Add this student to the Student Roster first, or import their details from Excel.");
        }
        enroll(scope, id, scope.year(input.year()), AcademicScope.code(input.section(), 50));
    }

    public Preview preview(ImportTarget target, MultipartFile workbook, String year, String section) {
        return plan(target, workbook, year, section, false).preview();
    }

    @Transactional
    public Preview apply(ImportTarget target, MultipartFile workbook, String year, String section, String fingerprint) {
        ImportPlan plan = plan(target, workbook, year, section, true);
        Preview preview = plan.preview();
        if (!preview.fingerprint().equals(fingerprint)) {
            throw new ConflictException("The workbook or roster changed. Preview the import again.");
        }
        if (preview.invalid() == preview.rows().size()) {
            throw new IllegalArgumentException("The workbook has no valid student rows to import.");
        }
        boolean current = target.current();
        var sections = new java.util.LinkedHashMap<ImportSection, List<String>>();
        try {
            for (ImportRow row : preview.rows().stream().sorted(java.util.Comparator.comparing(ImportRow::studentId)).toList()) {
                if ("Invalid".equals(row.action()) || "Unchanged".equals(row.action())) continue;
                var values = Map.of("id", row.studentId(), "name", row.name(), "email", row.email(),
                        "year", row.year(), "section", row.section(), "branch", row.branch());
                RosterState prior = plan.previous().get(row.studentId());
                if (prior == null) {
                    jdbc.update("""
                            INSERT INTO student_roster(student_id,name,email,branch,academic_year,section)
                            VALUES (:id,:name,:email,:branch,:year,:section)
                            """, values);
                } else if (current && !prior.matchesRoster(row)) {
                    jdbc.update("""
                            UPDATE student_roster SET name=:name,email=:email,branch=:branch,
                              academic_year=:year,section=:section,version=version+1 WHERE student_id=:id
                            """, values);
                } else if (!row.name().equals(prior.name()) || !row.email().equals(prior.email())) {
                    jdbc.update("UPDATE student_roster SET name=:name,email=:email,version=version+1 WHERE student_id=:id", values);
                }
                var group = new ImportSection(new AcademicScope(target.sessionYear(), target.semester(), row.branch()),
                        row.year(), row.section());
                sections.computeIfAbsent(group, key -> new ArrayList<>()).add(row.studentId());
            }
            sections.forEach((group, ids) -> enroll(group.scope(), ids, sectionId(group.scope(), group.year(), group.section())));
        } catch (DuplicateKeyException e) {
            throw new ConflictException("A student or email was added by another admin. Preview the workbook again.");
        }
        return preview;
    }

    private ImportPlan plan(ImportTarget target, MultipartFile workbook, String defaultYear, String defaultSection, boolean lock) {
        var source = AcademicRosterRows.read(AcademicWorkbook.readRosterSheet(workbook));
        List<String> ids = source.students().stream().map(AcademicRosterRows.Student::id)
                .filter(id -> !id.isBlank() && id.length() <= 32).distinct().sorted().toList();
        var previous = new HashMap<String, RosterState>();
        if (!ids.isEmpty()) {
            jdbc.query("""
                    SELECT r.student_id,r.version,r.name,r.email,s.branch,s.year_level,s.section_name,
                           r.branch,r.academic_year,r.section
                    FROM student_roster r LEFT JOIN academic_enrollments e
                       ON e.student_id=r.student_id AND e.session_year=:session AND e.semester=:semester
                    LEFT JOIN academic_sections s ON s.id=e.section_id
                    WHERE r.student_id IN (:ids) ORDER BY r.student_id
                    """ + (lock ? " FOR UPDATE" : ""),
                    Map.of("ids", ids, "session", target.sessionYear(), "semester", target.semester()),
                    rs -> { previous.put(rs.getString(1), new RosterState(rs.getInt(2), rs.getString(3), rs.getString(4),
                            rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9), rs.getString(10))); });
        }
        var knownEmails = new HashMap<String, String>();
        List<String> emails = source.students().stream().map(AcademicRosterRows.Student::email)
                .filter(email -> !email.isBlank() && email.length() <= 255).distinct().toList();
        if (!emails.isEmpty()) {
            jdbc.query("SELECT email,student_id FROM student_roster WHERE email IN (:emails)", Map.of("emails", emails),
                    rs -> { knownEmails.put(rs.getString(1), rs.getString(2)); });
        }
        var seen = new HashSet<String>();
        var results = new ArrayList<ImportRow>();
        boolean current = target.current();
        for (AcademicRosterRows.Student row : source.students()) {
            String id = row.id();
            String name = row.name();
            String email = row.email();
            String branch = defaultIfBlank(row.branch(), target.branch());
            String year = defaultIfBlank(row.year(), defaultYear);
            String section = defaultIfBlank(row.section(), defaultSection);
            String action;
            String error = null;
            try {
                if (id.isBlank() || id.length() > 32) throw new IllegalArgumentException("Missing or invalid student ID.");
                AcademicScope.required(name, 255);
                if (email.length() > 255 || !email.startsWith(id.toLowerCase(Locale.ROOT) + "@")
                        || emailRoles.resolveOAuthRole(email) != Role.STUDENT) {
                    throw new IllegalArgumentException("Enter the institutional email matching the student ID.");
                }
                if (knownEmails.containsKey(email) && !id.equalsIgnoreCase(knownEmails.get(email))) {
                    throw new IllegalArgumentException("Email already belongs to another student.");
                }
                if (branch.isBlank()) throw new IllegalArgumentException("Enter a Branch for this row.");
                var scope = new AcademicScope(target.sessionYear(), target.semester(), branch);
                if (target.strictBranch() && !target.branch().isBlank() && !target.branch().equals(scope.branch())) {
                    throw new IllegalArgumentException("The row branch must match the selected branch.");
                }
                branch = scope.branch();
                year = scope.year(year);
                section = AcademicScope.code(section, 50);
                if (!seen.add(id)) throw new IllegalArgumentException("Duplicate student ID.");
                RosterState state = previous.get(id);
                if (state == null || state.branch() == null) action = "Add";
                else {
                    boolean matchesTerm = branch.equals(state.branch()) && year.equals(state.year()) && section.equals(state.section());
                    boolean matchesRoster = !current || (branch.equals(state.rosterBranch())
                            && year.equals(state.rosterYear()) && section.equals(state.rosterSection()));
                    action = matchesTerm && matchesRoster && name.equals(state.name()) && email.equals(state.email())
                            ? "Unchanged" : "Update";
                }
            } catch (IllegalArgumentException | com.selva.authportal.exception.InvalidInstitutionalEmailException e) {
                action = "Invalid";
                error = e.getMessage();
            }
            results.add(new ImportRow(row.row(), id, name, email, branch, year, section, action, error));
        }
        String fingerprint = fingerprint(target, results, previous, workbook);
        return new ImportPlan(new Preview(results, count(results, "Add"), count(results, "Update"),
                count(results, "Unchanged"), count(results, "Invalid"), fingerprint, source.sheet(),
                sessionWarning(target, source.academicYears())), previous);
    }

    private static String sessionWarning(ImportTarget target, List<String> workbookYears) {
        String selected = target.sessionYear() + "-" + (target.sessionYear() + 1);
        String selectedDigits = selected.replace("-", "");
        var mismatches = workbookYears.stream()
                .filter(year -> !year.replaceAll("[^0-9]", "").equals(selectedDigits)).toList();
        return mismatches.isEmpty() ? null : "Workbook AY: " + String.join(", ", mismatches)
                + ". Selected academic session: " + selected + ". Confirm the selected session before importing.";
    }

    private String fingerprint(ImportTarget target, List<ImportRow> results, Map<String, RosterState> prior, MultipartFile workbook) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update(workbook.getBytes());
            digest.update((target.toString() + results + new java.util.TreeMap<>(prior)).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException | java.io.IOException e) {
            throw new IllegalArgumentException("Could not verify the workbook.");
        }
    }

    private static String defaultIfBlank(String value, String fallback) {
        return value.isBlank() ? fallback : value;
    }

    private static long count(List<ImportRow> rows, String action) {
        return rows.stream().filter(row -> row.action().equals(action)).count();
    }

    private void enroll(AcademicScope scope, String id, String year, String section) {
        enroll(scope, List.of(id), sectionId(scope, year, section));
    }

    private void enroll(AcademicScope scope, List<String> ids, long sectionId) {
        var params = Map.of("session", scope.sessionYear(), "semester", scope.semester(), "ids", ids,
                "section", sectionId, "now", System.currentTimeMillis());
        jdbc.update("""
                INSERT INTO academic_enrollments(session_year,semester,student_id,section_id)
                SELECT :session,:semester,r.student_id,:section FROM student_roster r
                WHERE r.student_id IN (:ids) ORDER BY r.student_id
                ON DUPLICATE KEY UPDATE section_id=:section
                """, params);
        jdbc.update("""
                INSERT INTO academic_work_audience(work_id,student_id)
                SELECT w.id,e.student_id FROM academic_labs l JOIN academic_work w ON w.lab_id=l.id
                JOIN academic_enrollments e ON e.section_id=l.section_id
                WHERE l.section_id=:section AND e.student_id IN (:ids)
                  AND w.published_ms IS NOT NULL AND (w.deadline_ms IS NULL OR w.deadline_ms>=:now OR w.allow_late=TRUE)
                ON DUPLICATE KEY UPDATE student_id=academic_work_audience.student_id
                """, params);
        record("STUDENTS_ENROLLED", "SECTION", sectionId, "students " + ids.size());
    }

    private long sectionId(AcademicScope scope, String year, String section) {
        var params = new HashMap<>(scope.params());
        params.put("year", year);
        params.put("section", section);
        jdbc.update("""
                INSERT INTO academic_sections(session_year,semester,branch,year_level,section_name)
                VALUES (:session,:semester,:branch,:year,:section)
                ON DUPLICATE KEY UPDATE id=id
                """, params);
        return jdbc.queryForObject("""
                SELECT s.id FROM academic_sections s WHERE %s AND s.year_level=:year AND s.section_name=:section
                """.formatted(SCOPE), params, Long.class);
    }
}
