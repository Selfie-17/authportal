package com.selva.authportal.testsupport;

import com.selva.authportal.model.AuthProvider;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.UserRepository;
import com.selva.authportal.service.AcademicAdminService;
import com.selva.authportal.service.AcademicScope;
import com.selva.authportal.service.AcademicWorkService;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/** Builds invented faculty, students, sections and labs through the real services. */
public class LabFixture {

    private final AcademicWorkService works;
    private final AcademicAdminService admin;
    private final UserRepository users;
    private final NamedParameterJdbcTemplate jdbc;

    public LabFixture(AcademicWorkService works, AcademicAdminService admin, UserRepository users,
                      NamedParameterJdbcTemplate jdbc) {
        this.works = works;
        this.admin = admin;
        this.users = users;
        this.jdbc = jdbc;
    }

    public User user(String name, String email, Role role) {
        return users.save(User.builder().name(name).email(email).role(role)
                .authProvider(AuthProvider.GOOGLE).enabled(true).build());
    }

    /** Adds the roster row and enrolment, and returns the student's account. */
    public User student(String studentId, AcademicScope scope, String year, String section) {
        String email = studentId.toLowerCase() + "@rguktn.ac.in";
        jdbc.update("""
                INSERT INTO student_roster(student_id, name, email, branch, academic_year, section)
                VALUES (:id, :name, :email, :branch, :year, :section)
                """, Map.of("id", studentId, "name", "Student " + studentId, "email", email,
                "branch", scope.branch(), "year", year, "section", section));
        jdbc.update("""
                INSERT INTO academic_enrollments(session_year, semester, student_id, section_id)
                VALUES (:session, :semester, :student, :section)
                """, Map.of("session", scope.sessionYear(), "semester", scope.semester(), "student", studentId,
                "section", section(scope, year, section)));
        return user("Student " + studentId, email, Role.STUDENT);
    }

    public long section(AcademicScope scope, String year, String name) {
        var keys = Map.of("session", scope.sessionYear(), "semester", scope.semester(), "branch", scope.branch(),
                "year", year, "name", name);
        jdbc.update("""
                INSERT IGNORE INTO academic_sections(session_year, semester, branch, year_level, section_name)
                VALUES (:session, :semester, :branch, :year, :name)
                """, keys);
        return jdbc.queryForObject("""
                SELECT id FROM academic_sections WHERE session_year=:session AND semester=:semester
                    AND branch=:branch AND year_level=:year AND section_name=:name
                """, keys, Long.class);
    }

    public long course(AcademicScope scope, String name) {
        admin.createCourse(scope, name);
        return jdbc.queryForObject("""
                SELECT id FROM academic_lab_courses WHERE session_year=:session AND semester=:semester
                    AND branch=:branch AND lab_name=:name
                """, Map.of("session", scope.sessionYear(), "semester", scope.semester(),
                "branch", scope.branch(), "name", name), Long.class);
    }

    public long lab(AcademicScope scope, long courseId, long sectionId, User... teachers) {
        admin.assignCourse(scope, new AcademicAdminService.LabAssignment(courseId, List.of(sectionId),
                java.util.Arrays.stream(teachers).map(User::getId).toList()));
        return jdbc.queryForObject("SELECT id FROM academic_labs WHERE section_id=:section AND course_id=:course",
                Map.of("section", sectionId, "course", courseId), Long.class);
    }

    public long week(long labId, int week) {
        return jdbc.queryForObject("SELECT id FROM academic_work WHERE lab_id=:lab AND week_number=:week",
                Map.of("lab", labId, "week", week), Long.class);
    }

    public long publishedWeek(User teacher, long labId, int week) throws Exception {
        long workId = week(labId, week);
        works.uploadResources(teacher, workId, List.of(pdf("Week_" + week + "_Manual.pdf")), "LAB_MANUAL", null);
        works.publishWeek(teacher, labId, workId, new AcademicWorkService.TitleInput("Week " + week, null));
        return workId;
    }

    public static MockMultipartFile pdf(String name) {
        return new MockMultipartFile("files", name, "application/pdf",
                "%PDF-1.4\n%test".getBytes(StandardCharsets.UTF_8));
    }

    public static MockMultipartFile code(String name) {
        return new MockMultipartFile("files", name, "text/plain",
                "int main(){return 0;}".getBytes(StandardCharsets.UTF_8));
    }
}
