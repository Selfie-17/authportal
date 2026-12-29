package com.selva.authportal;

import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.UserRepository;
import com.selva.authportal.security.CustomUserDetails;
import com.selva.authportal.service.AcademicAdminService;
import com.selva.authportal.service.AcademicScope;
import com.selva.authportal.service.AcademicWorkService;
import com.selva.authportal.testsupport.LabFixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultMatcher;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Administrators and the teachers of a subject change its name. Nothing else of the subject changes. */
@SpringBootTest
class SubjectRenameTest {
    private static final AcademicScope SCOPE = new AcademicScope(2093, 1, "MECH");

    @Autowired private WebApplicationContext app;
    @Autowired private UserRepository users;
    @Autowired private AcademicWorkService works;
    @Autowired private AcademicAdminService academicAdmin;
    @Autowired private NamedParameterJdbcTemplate named;
    @Autowired private JdbcTemplate jdbc;

    private MockMvc mvc;
    private User teacher, outsider, admin, student;
    private long course, lab, week;

    @BeforeEach
    void setUp() throws Exception {
        clean();
        mvc = MockMvcBuilders.webAppContextSetup(app).apply(springSecurity()).build();
        var fixture = new LabFixture(works, academicAdmin, users, named);
        teacher = fixture.user("Rename Teacher", "rename.t@example.test", Role.TEACHER);
        outsider = fixture.user("Rename Other", "rename.o@example.test", Role.TEACHER);
        admin = fixture.user("Rename Admin", "rename.admin@example.test", Role.ADMIN);
        student = fixture.student("N350001", SCOPE, "E2", "1");
        fixture.student("N350002", SCOPE, "E2", "2");
        course = fixture.course(SCOPE, "OOPS");
        fixture.course(SCOPE, "Taken");
        lab = fixture.lab(SCOPE, course, fixture.section(SCOPE, "E2", "1"), teacher);
        fixture.lab(SCOPE, course, fixture.section(SCOPE, "E2", "2"), outsider);
        works.lab(teacher, lab);
        week = fixture.publishedWeek(teacher, lab, 1);
        works.submit(student, week, List.of(LabFixture.code("a.c"), LabFixture.pdf("r.pdf")));
    }

    @AfterEach
    void clean() {
        String mine = "JOIN academic_work w ON w.id=%s JOIN academic_labs l ON l.id=w.lab_id JOIN academic_sections s ON s.id=l.section_id WHERE s.session_year=2093 AND s.branch='MECH'";
        for (String sql : List.of(
                "DELETE x FROM academic_handin_files x JOIN academic_handins h ON h.id=x.handin_id " + mine.formatted("h.work_id"),
                "DELETE h FROM academic_handins h " + mine.formatted("h.work_id"),
                "DELETE a FROM academic_work_audience a " + mine.formatted("a.work_id"),
                "DELETE f FROM academic_lab_faculty f JOIN academic_labs l ON l.id=f.lab_id JOIN academic_sections s ON s.id=l.section_id WHERE s.session_year=2093 AND s.branch='MECH'",
                "DELETE w FROM academic_work w JOIN academic_labs l ON l.id=w.lab_id JOIN academic_sections s ON s.id=l.section_id WHERE s.session_year=2093 AND s.branch='MECH'",
                "DELETE l FROM academic_labs l JOIN academic_sections s ON s.id=l.section_id WHERE s.session_year=2093 AND s.branch='MECH'",
                "DELETE FROM academic_lab_courses WHERE session_year=2093 AND branch='MECH'",
                "DELETE FROM academic_enrollments WHERE student_id LIKE 'N35000%'",
                "DELETE FROM academic_sections WHERE session_year=2093 AND branch='MECH'",
                "DELETE FROM student_roster WHERE student_id LIKE 'N35000%'",
                "DELETE FROM users WHERE email LIKE 'rename.%' OR email LIKE 'n35000%'")) {
            jdbc.update(sql);
        }
    }

    private void rename(User who, long id, String name, ResultMatcher expected) throws Exception {
        mvc.perform(patch("/api/academics/lab-courses/" + id).with(user(new CustomUserDetails(who)))
                .contentType("application/json").content("{\"name\":\"" + name + "\"}")).andExpect(expected);
    }

    private Map<String, Object> subject() {
        return jdbc.queryForMap("SELECT id,session_year,semester,branch,lab_name,evaluator_profile FROM academic_lab_courses WHERE id=?", course);
    }

    @Test
    void bothRolesRenameASubjectAndEveryPageShowsTheNewName() throws Exception {
        var before = subject();
        for (var turn : List.of(Map.entry(teacher, "Java Programming"), Map.entry(admin, "Object Oriented Programming (26CS2181)"))) {
            rename(turn.getKey(), course, "  " + turn.getValue() + "  ", status().isNoContent());
            String name = turn.getValue();
            assertThat(subject()).containsEntry("lab_name", name).containsEntry("evaluator_profile", "oop_java_lab")
                    .containsEntry("id", before.get("id")).containsEntry("session_year", 2093).containsEntry("semester", 1).containsEntry("branch", "MECH");
            assertThat(works.facultyLabs(teacher)).singleElement().satisfies(l -> assertThat(l).containsEntry("name", name).containsEntry("courseId", course));
            assertThat(works.facultyLabs(outsider)).singleElement().satisfies(l -> assertThat(l).containsEntry("name", name));
            assertThat((Map<String, Object>) works.lab(admin, lab).get("lab")).containsEntry("name", name).containsEntry("id", lab);
            assertThat(works.studentLabs(student).toString()).contains(name);
            assertThat(academicAdmin.overview(SCOPE, false).get("courses").toString()).contains(name).doesNotContain("OOPS");
            assertThat(works.submissionsOverview(admin, new AcademicWorkService.SubmissionsOverviewFilter(null, null, null, null, null,
                    null, null, week, null, null, null, 0, 50)).toString()).contains(name);
        }
        assertThat(works.history(teacher, week, "N350001")).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE action='LAB_COURSE_RENAMED' AND target_id=?", Integer.class, String.valueOf(course))).isEqualTo(2);
    }

    @Test
    void wrongPeopleAndWrongNamesAreRefused() throws Exception {
        long taken = jdbc.queryForObject("SELECT id FROM academic_lab_courses WHERE session_year=2093 AND lab_name='Taken'", Long.class);
        rename(student, course, "Mine", status().isForbidden());
        rename(teacher, taken, "Mine", status().isForbidden());
        rename(admin, 0, "Mine", status().isNotFound());
        rename(teacher, course, "taken", status().isConflict());
        rename(teacher, course, "   ", status().isBadRequest());
        rename(admin, course, "x".repeat(121), status().isBadRequest());
        assertThat(subject()).containsEntry("lab_name", "OOPS").containsEntry("evaluator_profile", null);

        rename(admin, course, "Java Lab (26CS2181)", status().isNoContent());
        for (String lost : List.of("Java Lab", "Java Lab (26CS2182)", "(26CS2181) Java Lab")) rename(teacher, course, lost, status().isBadRequest());
        rename(teacher, course, "Java Laboratory (26CS2181)", status().isNoContent());
    }
}
