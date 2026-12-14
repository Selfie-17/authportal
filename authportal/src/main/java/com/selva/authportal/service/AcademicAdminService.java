package com.selva.authportal.service;

import com.selva.authportal.exception.ResourceNotFoundException;
import com.selva.authportal.exception.UserAlreadyExistsException;
import com.selva.authportal.model.Role;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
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

    public record LabInput(String year, String section, String labName) {}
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

    public record ImportTarget(int sessionYear, int semester, String branch) {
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

    public Map<String, Object> overview(AcademicScope scope) {
        var cohort = jdbc.queryForList("""
                SELECT s.id, s.year_level AS year, s.section_name AS section,
                  COUNT(e.student_id) AS students, COUNT(u.id) AS registered
                FROM academic_sections s LEFT JOIN academic_enrollments e ON e.section_id=s.id
                LEFT JOIN student_roster r ON r.student_id=e.student_id
                LEFT JOIN users u ON u.email=CONVERT(r.email USING utf8mb4) COLLATE utf8mb4_unicode_ci AND u.role='STUDENT'
                WHERE %s GROUP BY s.id,s.year_level,s.section_name ORDER BY s.year_level,s.section_name
                """.formatted(SCOPE), scope.params());
        var labs = jdbc.queryForList("""
                SELECT l.id,l.lab_name AS name,l.faculty_id AS facultyId,u.name AS facultyName,
                  s.year_level AS year,s.section_name AS section
                FROM academic_labs l JOIN academic_sections s ON s.id=l.section_id
                LEFT JOIN users u ON u.id=l.faculty_id
                WHERE %s ORDER BY s.year_level,s.section_name,l.lab_name
                """.formatted(SCOPE), scope.params());
        var params = new HashMap<>(scope.params());
        params.put("now", System.currentTimeMillis());
        var weeks = jdbc.queryForList("""
                SELECT w.id,l.id AS labId,l.lab_name AS lab,s.year_level AS year,s.section_name AS section,
                  w.week_number AS week,w.title,w.deadline_ms AS deadline,
                  COUNT(a.student_id) AS assigned,COUNT(h.id) AS submitted,
                  COUNT(CASE WHEN w.deadline_ms<:now AND h.id IS NULL THEN a.student_id END) AS missing,
                  COUNT(h.marks) AS graded,ROUND(AVG(h.marks),2) AS averageMarks
                FROM academic_work w JOIN academic_labs l ON l.id=w.lab_id
                JOIN academic_sections s ON s.id=l.section_id
                LEFT JOIN academic_work_audience a ON a.work_id=w.id
                LEFT JOIN academic_handins h ON h.work_id=a.work_id AND h.student_id=a.student_id
                   AND h.revision=(SELECT MAX(x.revision) FROM academic_handins x WHERE x.work_id=a.work_id AND x.student_id=a.student_id)
                WHERE %s AND w.published_ms IS NOT NULL
                GROUP BY w.id,l.id,l.lab_name,s.year_level,s.section_name,w.week_number,w.title,w.deadline_ms
                ORDER BY s.year_level,s.section_name,l.lab_name,w.week_number
                """.formatted(SCOPE), params);
        return Map.of("years", scope.years(), "sections", cohort, "labs", labs, "weeks", weeks);
    }

    public List<Map<String, Object>> students(AcademicScope scope) {
        return jdbc.queryForList("""
                SELECT r.student_id AS studentId,r.name,r.email,s.year_level AS year,
                  s.section_name AS section,CASE WHEN u.id IS NULL THEN 0 ELSE 1 END AS registered
                FROM academic_sections s JOIN academic_enrollments e ON e.section_id=s.id
                JOIN student_roster r ON r.student_id=e.student_id
                LEFT JOIN users u ON u.email=CONVERT(r.email USING utf8mb4) COLLATE utf8mb4_unicode_ci AND u.role='STUDENT'
                WHERE %s ORDER BY s.year_level,s.section_name,r.student_id
                """.formatted(SCOPE), scope.params());
    }

    public List<Map<String, Object>> faculty() {
        return jdbc.queryForList("SELECT id,name,email FROM users WHERE role='TEACHER' AND enabled=TRUE ORDER BY name,id", Map.of());
    }

    @Transactional
    public void createLab(AcademicScope scope, LabInput input) {
        long section = sectionId(scope, scope.year(input.year()), AcademicScope.code(input.section(), 50));
        try {
            jdbc.update("INSERT INTO academic_labs(section_id,lab_name) VALUES (:section,:name)",
                    Map.of("section", section, "name", AcademicScope.required(input.labName(), 120)));
        } catch (DuplicateKeyException e) {
            throw new UserAlreadyExistsException("This lab already exists for the selected section.");
        }
    }

    @Transactional
    public void assign(long labId, long facultyId) {
        if (jdbc.update("""
                UPDATE academic_labs l JOIN users f ON f.id=:faculty AND f.role='TEACHER' AND f.enabled=TRUE
                SET l.faculty_id=f.id WHERE l.id=:lab
                """, Map.of("lab", labId, "faculty", facultyId)) == 0) {
            throw new IllegalArgumentException("Choose an available lab and active faculty member.");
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
            throw new UserAlreadyExistsException("The workbook or roster changed. Preview the import again.");
        }
        if (preview.invalid() == preview.rows().size()) {
            throw new IllegalArgumentException("The workbook has no valid student rows to import.");
        }
        boolean current = target.current();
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
                enroll(new AcademicScope(target.sessionYear(), target.semester(), row.branch()),
                        row.studentId(), row.year(), row.section());
            }
        } catch (DuplicateKeyException e) {
            throw new UserAlreadyExistsException("A student or email was added by another admin. Preview the workbook again.");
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
                if (!target.branch().isBlank() && !target.branch().equals(scope.branch())) {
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
        long sectionId = sectionId(scope, year, section);
        var params = Map.of("session", scope.sessionYear(), "semester", scope.semester(), "id", id,
                "section", sectionId, "now", System.currentTimeMillis());
        jdbc.update("""
                INSERT INTO academic_enrollments(session_year,semester,student_id,section_id)
                VALUES (:session,:semester,:id,:section)
                ON DUPLICATE KEY UPDATE section_id=:section
                """, params);
        jdbc.update("""
                INSERT INTO academic_work_audience(work_id,student_id)
                SELECT w.id,:id FROM academic_work w JOIN academic_labs l ON l.id=w.lab_id
                WHERE l.section_id=:section AND w.published_ms IS NOT NULL AND (w.deadline_ms>=:now OR w.allow_late=TRUE)
                ON DUPLICATE KEY UPDATE student_id=academic_work_audience.student_id
                """, params);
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
