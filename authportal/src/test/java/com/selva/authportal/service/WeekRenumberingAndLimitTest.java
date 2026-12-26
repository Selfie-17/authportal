package com.selva.authportal.service;

import com.selva.authportal.model.AuthProvider;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class WeekRenumberingAndLimitTest {

    @Autowired
    private AcademicWorkService academicWorkService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private NamedParameterJdbcTemplate jdbc;

    private User teacher;
    private long labA;
    private long labB;

    @BeforeEach
    void setUp() {
        teacher = userRepository.save(User.builder()
                .name("Renumber Teacher")
                .email("renumber-test@rguktn.ac.in")
                .role(Role.TEACHER)
                .authProvider(AuthProvider.LOCAL)
                .enabled(true)
                .build());

        jdbc.update("""
                INSERT INTO student_roster(student_id, name, email, branch, academic_year, section)
                VALUES ('N970001', 'Renumber Student', 'n970001@rguktn.ac.in', 'CSE', 'E2', 'CSE-R1')
                """, Map.of());

        jdbc.update("""
                INSERT INTO academic_sections(session_year, semester, branch, year_level, section_name)
                VALUES (2097, 2, 'CSE', 'E2', 'CSE-R1'),
                       (2097, 2, 'CSE', 'E2', 'CSE-R2')
                """, Map.of());
        long secA = jdbc.queryForObject(
                "SELECT id FROM academic_sections WHERE session_year=2097 AND section_name='CSE-R1'",
                Map.of(), Long.class);
        long secB = jdbc.queryForObject(
                "SELECT id FROM academic_sections WHERE session_year=2097 AND section_name='CSE-R2'",
                Map.of(), Long.class);

        jdbc.update("""
                INSERT INTO academic_lab_courses(session_year, semester, branch, lab_name)
                VALUES (2097, 2, 'CSE', 'Renumber Lab A'),
                       (2097, 2, 'CSE', 'Renumber Lab B')
                """, Map.of());
        long courseA = jdbc.queryForObject("SELECT id FROM academic_lab_courses WHERE lab_name='Renumber Lab A'", Map.of(), Long.class);
        long courseB = jdbc.queryForObject("SELECT id FROM academic_lab_courses WHERE lab_name='Renumber Lab B'", Map.of(), Long.class);

        jdbc.update("INSERT INTO academic_labs(course_id, section_id) VALUES (:c, :s)", Map.of("c", courseA, "s", secA));
        labA = jdbc.queryForObject("SELECT id FROM academic_labs WHERE course_id=:c AND section_id=:s", Map.of("c", courseA, "s", secA), Long.class);
        jdbc.update("INSERT INTO academic_labs(course_id, section_id) VALUES (:c, :s)", Map.of("c", courseB, "s", secB));
        labB = jdbc.queryForObject("SELECT id FROM academic_labs WHERE course_id=:c AND section_id=:s", Map.of("c", courseB, "s", secB), Long.class);

        jdbc.update("INSERT INTO academic_lab_faculty(lab_id, faculty_id) VALUES (:l, :f)", Map.of("l", labA, "f", teacher.getId()));
        jdbc.update("INSERT INTO academic_lab_faculty(lab_id, faculty_id) VALUES (:l, :f)", Map.of("l", labB, "f", teacher.getId()));

        // Seed 12 weeks in both labs
        for (int w = 1; w <= 12; w++) {
            jdbc.update("""
                    INSERT INTO academic_work(lab_id, week_number, title, instructions, require_code, require_pdf, allow_late)
                    VALUES (:l, :w, :t, '', TRUE, TRUE, TRUE)
                    """, Map.of("l", labA, "w", w, "t", "LabA Title " + w));
            jdbc.update("""
                    INSERT INTO academic_work(lab_id, week_number, title, instructions, require_code, require_pdf, allow_late)
                    VALUES (:l, :w, :t, '', TRUE, TRUE, TRUE)
                    """, Map.of("l", labB, "w", w, "t", "LabB Title " + w));
        }
    }

    private List<Map<String, Object>> weeksOf(long labId) {
        return jdbc.queryForList(
                "SELECT id, week_number AS weekNumber, title FROM academic_work WHERE lab_id = :lab ORDER BY week_number",
                Map.of("lab", labId));
    }

    @Test
    void scenariosAtoF_renumberingLimitIsolationAndDataIntegrity() throws Exception {
        // Scenario D: Reject 13th week when 12 already exist
        assertThatThrownBy(() -> academicWorkService.createNextWeek(teacher, labA))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("You can create a maximum of 12 weeks for this lab.");

        // Scenario F setup: attach submission, uploaded file, review & resource to Week 2 in Lab A
        var labABefore = weeksOf(labA);
        long work1Id = ((Number) labABefore.get(0).get("id")).longValue();
        long work2Id = ((Number) labABefore.get(1).get("id")).longValue();
        long now = System.currentTimeMillis();
        jdbc.update("UPDATE academic_work SET published_ms = :now WHERE id = :w", Map.of("now", now, "w", work2Id));
        jdbc.update("INSERT INTO academic_work_audience(work_id, student_id) VALUES (:w, 'N970001')", Map.of("w", work2Id));
        jdbc.update("""
                INSERT INTO academic_handins(work_id, student_id, revision, submitted_ms, late, feedback, marks)
                VALUES (:w, 'N970001', 1, :now, FALSE, 'Great work', 95.00)
                """, Map.of("w", work2Id, "now", now));
        long handinId = jdbc.queryForObject(
                "SELECT id FROM academic_handins WHERE work_id = :w AND student_id = 'N970001'",
                Map.of("w", work2Id), Long.class);
        jdbc.update("""
                INSERT INTO academic_handin_files(handin_id, storage_key, filename)
                VALUES (:h, 'renumber/test.c', 'solution.c')
                """, Map.of("h", handinId));

        // Scenario A: Delete Week 1 -> Week 2 was published, so no week changes its number
        academicWorkService.deleteWeek(teacher, labA, work1Id);
        var afterDelete1 = weeksOf(labA);
        assertThat(afterDelete1).hasSize(11);
        assertThat(afterDelete1).extracting(r -> ((Number) r.get("weekNumber")).intValue())
                .containsExactly(2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12);
        assertThat(((Number) afterDelete1.get(0).get("id")).longValue()).isEqualTo(work2Id);
        assertThat(afterDelete1.get(0).get("title")).isEqualTo("LabA Title 2");

        // Scenario F verification: hand-in, file, feedback, and marks still linked to work2Id (still Week 2)
        var linked = jdbc.queryForList("""
                SELECT h.work_id AS workId, h.feedback, h.marks, f.filename
                FROM academic_handins h
                JOIN academic_handin_files f ON f.handin_id = h.id
                WHERE h.id = :h
                """, Map.of("h", handinId));
        assertThat(linked).hasSize(1);
        assertThat(((Number) linked.get(0).get("workId")).longValue()).isEqualTo(work2Id);
        assertThat(linked.get(0).get("feedback")).isEqualTo("Great work");
        assertThat(linked.get(0).get("filename")).isEqualTo("solution.c");

        // Scenario E verification: Lab B completely untouched (still 1..12)
        var labBAfter = weeksOf(labB);
        assertThat(labBAfter).hasSize(12);
        assertThat(labBAfter).extracting(r -> ((Number) r.get("weekNumber")).intValue())
                .containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12);

        // Scenario B: Creating a replacement week fills the free number
        var created12 = academicWorkService.createNextWeek(teacher, labA);
        assertThat(((Number) created12.get("week")).intValue()).isEqualTo(1);
        assertThat(weeksOf(labA)).hasSize(12);

        // Attempting again still rejects at 12
        assertThatThrownBy(() -> academicWorkService.createNextWeek(teacher, labA))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("You can create a maximum of 12 weeks for this lab.");

        // Scenario C: Delete Week 5 from the 12-week sequence -> later drafts move up, the published week keeps its number
        long work5Id = ((Number) weeksOf(labA).get(4).get("id")).longValue();
        academicWorkService.deleteWeek(teacher, labA, work5Id);
        var afterDelete5 = weeksOf(labA);
        assertThat(afterDelete5).hasSize(11);
        assertThat(afterDelete5).extracting(r -> ((Number) r.get("weekNumber")).intValue())
                .containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11);
    }
}
