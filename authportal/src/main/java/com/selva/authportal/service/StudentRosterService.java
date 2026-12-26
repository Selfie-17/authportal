package com.selva.authportal.service;

import com.selva.authportal.dto.UserResponse;
import com.selva.authportal.exception.ResourceNotFoundException;
import com.selva.authportal.exception.UserAlreadyExistsException;
import com.selva.authportal.model.Role;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class StudentRosterService {
    private static final String ROSTER_JOIN = """
            FROM student_roster r LEFT JOIN users u
                ON u.email = CONVERT(r.email USING utf8mb4) COLLATE utf8mb4_unicode_ci AND u.role = 'STUDENT'
            """;
    private static final String SELECT_STUDENT = """
            SELECT r.student_id, r.name, r.email, r.branch, r.academic_year, r.section, r.version,
                   CASE WHEN u.id IS NULL THEN FALSE ELSE TRUE END AS registered
            """;
    private static final String FILTERS = """
            WHERE (:search = '' OR LOWER(r.student_id) LIKE :pattern ESCAPE '!'
                      OR LOWER(r.name) LIKE :pattern ESCAPE '!')
              AND (:branch = '' OR r.branch = :branch)
              AND (:academicYear = '' OR r.academic_year = :academicYear)
              AND (:section = '' OR r.section = :section)
              AND (:status = '' OR (:status = 'registered' AND u.id IS NOT NULL)
                     OR (:status = 'pending' AND u.id IS NULL))
            """;

    private final NamedParameterJdbcTemplate jdbc;
    private final EmailRoleResolver emailRoles;

    public record StudentDetails(
            @NotBlank @Size(max = 255) String name,
            @NotBlank @Email @Size(max = 255) String email,
            @NotBlank @Size(max = 50) String branch,
            @NotBlank @Size(max = 50) String academicYear,
            @NotBlank @Size(max = 50) String section) {}

    public record Student(String studentId, String name, String email, String branch,
                          String academicYear, String section, int version, boolean registered) {}

    public record Section(String branch, String academicYear, String section) {}

    public record RosterPage(List<Student> students, long totalItems, List<Section> sections) {}

    @Transactional(readOnly = true)
    public boolean isOnRoster(String email) {
        return !jdbc.queryForList("SELECT student_id FROM student_roster WHERE email=:email",
                Map.of("email", email.trim().toLowerCase(Locale.ROOT)), String.class).isEmpty();
    }

    @Transactional(readOnly = true)
    public UserResponse applyVerifiedStudentProfile(UserResponse profile) {
        jdbc.query("""
                SELECT r.name,COALESCE(s.branch,r.branch),COALESCE(s.year_level,r.academic_year),
                       COALESCE(s.section_name,r.section)
                FROM student_roster r LEFT JOIN academic_enrollments e
                    ON e.student_id=r.student_id AND e.session_year=:session AND e.semester=:semester
                LEFT JOIN academic_sections s ON s.id=e.section_id
                WHERE r.email=:email
                """, Map.of("email", profile.getEmail(), "session", AcademicScope.currentSessionYear(),
                        "semester", AcademicScope.currentSemester()),
                rs -> {
                    profile.setName(rs.getString(1));
                    profile.setBranch(rs.getString(2));
                    profile.setAcademicYear(rs.getString(3));
                    profile.setSection(rs.getString(4));
                });
        return profile;
    }

    @Transactional(readOnly = true)
    public RosterPage list(String query, String branch, String academicYear, String section,
                           String status, int page, int size) {
        if (page < 0 || size < 1 || size > 100 || (long) page * size > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Invalid roster page or page size.");
        }
        if (!List.of("", "registered", "pending").contains(status)) {
            throw new IllegalArgumentException("Invalid registration status.");
        }

        String search = query.strip().toLowerCase(Locale.ROOT);
        String escaped = search.replace("!", "!!").replace("%", "!%").replace("_", "!_");
        var params = new MapSqlParameterSource()
                .addValue("search", search).addValue("pattern", "%" + escaped + "%")
                .addValue("branch", branch).addValue("academicYear", academicYear)
                .addValue("section", section).addValue("status", status)
                .addValue("size", size).addValue("offset", page * size);

        long totalItems = jdbc.queryForObject("SELECT COUNT(*) " + ROSTER_JOIN + FILTERS, params, Long.class);
        List<Student> students = jdbc.query(SELECT_STUDENT + ROSTER_JOIN + FILTERS
                + "ORDER BY r.student_id LIMIT :size OFFSET :offset", params, this::mapStudent);
        List<Section> sections = jdbc.query("""
                SELECT DISTINCT branch, academic_year, section FROM student_roster
                ORDER BY branch, academic_year, section
                """, (rs, row) -> new Section(rs.getString(1), rs.getString(2), rs.getString(3)));
        return new RosterPage(students, totalItems, sections);
    }

    @Transactional
    public Student add(String studentId, StudentDetails details) {
        String id = studentId.strip().toUpperCase(Locale.ROOT);
        var params = details(id, details);
        try {
            jdbc.update("""
                    INSERT INTO student_roster (student_id, name, email, branch, academic_year, section)
                    VALUES (:id, :name, :email, :branch, :academicYear, :section)
                    """, params);
        } catch (DuplicateKeyException e) {
            throw new UserAlreadyExistsException("This student ID or email is already in the roster.");
        }
        return get(id);
    }

    @Transactional
    public Student update(String studentId, StudentDetails details, int version) {
        var params = details(studentId, details).addValue("version", version);
        int updated;
        try {
            updated = jdbc.update("""
                    UPDATE student_roster
                    SET name = :name, email = :email, branch = :branch, academic_year = :academicYear,
                        section = :section, version = version + 1
                    WHERE student_id = :id AND version = :version
                    """, params);
        } catch (DuplicateKeyException e) {
            throw new UserAlreadyExistsException("This email is already in the roster.");
        }
        if (updated == 0) {
            get(studentId);
            throw new UserAlreadyExistsException("Another admin updated this student. Reopen the record and try again.");
        }
        return get(studentId);
    }

    private MapSqlParameterSource details(String id, StudentDetails details) {
        String email = details.email().strip().toLowerCase(Locale.ROOT);
        if (emailRoles.resolveRole(email) != Role.STUDENT || !email.startsWith(id.toLowerCase(Locale.ROOT) + "@")) {
            throw new IllegalArgumentException("Enter the institutional student email for this student ID.");
        }
        return new MapSqlParameterSource()
                .addValue("id", id).addValue("email", email).addValue("name", details.name().strip())
                .addValue("branch", details.branch().strip().toUpperCase(Locale.ROOT))
                .addValue("academicYear", details.academicYear().strip().toUpperCase(Locale.ROOT))
                .addValue("section", details.section().strip().toUpperCase(Locale.ROOT));
    }

    private Student get(String studentId) {
        return jdbc.query(SELECT_STUDENT + ROSTER_JOIN + "WHERE r.student_id = :id",
                        Map.of("id", studentId), this::mapStudent).stream().findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("Student roster record was not found."));
    }

    private Student mapStudent(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new Student(rs.getString("student_id"), rs.getString("name"), rs.getString("email"),
                rs.getString("branch"), rs.getString("academic_year"), rs.getString("section"),
                rs.getInt("version"), rs.getBoolean("registered"));
    }
}
