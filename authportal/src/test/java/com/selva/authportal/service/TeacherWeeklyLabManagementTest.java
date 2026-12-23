package com.selva.authportal.service;

import com.selva.authportal.exception.ResourceNotFoundException;
import com.selva.authportal.model.AuthProvider;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class TeacherWeeklyLabManagementTest {

    @Autowired
    private AcademicWorkService academicWorkService;

    @Autowired
    private AcademicAdminService academicAdminService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private NamedParameterJdbcTemplate jdbc;

    @Test
    void fullWeeklyLabLifecycleEnforcesDefaultWeeksCrudPublishAndStudentVisibility() throws Exception {
        User teacher = userRepository.save(User.builder()
                .name("Weekly Lab Teacher")
                .email("weekly-teacher-test@rguktn.ac.in")
                .role(Role.TEACHER)
                .authProvider(AuthProvider.LOCAL)
                .enabled(true)
                .build());

        User otherTeacher = userRepository.save(User.builder()
                .name("Other Teacher")
                .email("weekly-other-test@rguktn.ac.in")
                .role(Role.TEACHER)
                .authProvider(AuthProvider.LOCAL)
                .enabled(true)
                .build());

        String studentId = "N990099";
        String studentEmail = "n990099@rguktn.ac.in";
        User student = userRepository.save(User.builder()
                .name("Weekly Test Student")
                .email(studentEmail)
                .role(Role.STUDENT)
                .authProvider(AuthProvider.GOOGLE)
                .enabled(true)
                .build());

        jdbc.update("""
                INSERT INTO student_roster(student_id, name, email, branch, academic_year, section)
                VALUES (:id, :name, :email, 'CSE', 'E4', 'T9')
                """, Map.of("id", studentId, "name", "Weekly Test Student", "email", studentEmail));

        jdbc.update("""
                INSERT INTO academic_sections(session_year, semester, branch, year_level, section_name)
                VALUES (2099, 2, 'CSE', 'E4', 'T9')
                """, Map.of());
        long sectionId = jdbc.queryForObject("""
                SELECT id FROM academic_sections WHERE session_year=2099 AND semester=2 AND branch='CSE' AND year_level='E4' AND section_name='T9'
                """, Map.of(), Long.class);

        jdbc.update("""
                INSERT INTO academic_enrollments(session_year, semester, student_id, section_id)
                VALUES (2099, 2, :studentId, :sectionId)
                """, Map.of("studentId", studentId, "sectionId", sectionId));

        var scope = new AcademicScope(2099, 2, "CSE");
        academicAdminService.createCourse(scope, "Weekly Lifecycle Lab");
        long courseId = jdbc.queryForObject("""
                SELECT id FROM academic_lab_courses WHERE session_year=2099 AND semester=2 AND branch='CSE' AND lab_name='Weekly Lifecycle Lab'
                """, Map.of(), Long.class);

        // 1. Assigning a lab to a teacher auto-generates 12 Draft weeks without duplicates
        academicAdminService.assignCourse(scope, new AcademicAdminService.LabAssignment(courseId, List.of(sectionId), List.of(teacher.getId())));
        long labId = jdbc.queryForObject(
                "SELECT id FROM academic_labs WHERE section_id=:section AND course_id=:course",
                Map.of("section", sectionId, "course", courseId), Long.class);

        @SuppressWarnings("unchecked")
        var weeks = (List<Map<String, Object>>) academicWorkService.lab(teacher, labId).get("weeks");
        assertThat(weeks).hasSize(12);
        assertThat(weeks).extracting(w -> ((Number) w.get("week")).intValue())
                .containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12);
        assertThat(weeks).allMatch(w -> w.get("published") == null);

        // Re-assigning another faculty or re-opening does not create duplicate weeks
        assertThat((List<?>) academicWorkService.lab(teacher, labId).get("weeks")).hasSize(12);

        // 2. Draft weeks are strictly hidden from students (lists + direct resource URLs)
        assertThat(academicWorkService.studentWorks(student, labId)).isEmpty();
        long week1Id = ((Number) weeks.getFirst().get("id")).longValue();
        assertThatThrownBy(() -> academicWorkService.listResources(student, week1Id))
                .isInstanceOf(ResourceNotFoundException.class);

        // 3. Creating a 13th week is rejected by the 12-week cap
        long week12Id = ((Number) weeks.getLast().get("id")).longValue();
        assertThatThrownBy(() -> academicWorkService.createNextWeek(teacher, labId))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("You can create a maximum of 12 weeks for this lab.");

        // 4. Unauthorized teacher is rejected
        assertThatThrownBy(() -> academicWorkService.createNextWeek(otherTeacher, labId))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> academicWorkService.deleteWeek(otherTeacher, labId, week12Id))
                .isInstanceOf(ResourceNotFoundException.class);

        // 5. Publishing validates required title & uploaded material
        assertThatThrownBy(() -> academicWorkService.publishWeek(teacher, labId, week1Id, new AcademicWorkService.TitleInput("   ", null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("title");
        assertThatThrownBy(() -> academicWorkService.publishWeek(teacher, labId, week1Id, new AcademicWorkService.TitleInput("Week 1 – Pointers", null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("material");

        var docxFile = new MockMultipartFile(
                "files", "pointers-manual.docx",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                new byte[]{'P', 'K', 0x03, 0x04, 0x14, 0x00});
        academicWorkService.uploadResources(teacher, week1Id, List.of(docxFile), null, null);
        var published = academicWorkService.publishWeek(
                teacher, labId, week1Id, new AcademicWorkService.TitleInput("Week 1 – Pointers", null));
        @SuppressWarnings("unchecked")
        var publishedWeek = (Map<String, Object>) published.get("week");
        assertThat(publishedWeek.get("published")).isNotNull();
        assertThat(publishedWeek.get("title")).isEqualTo("Week 1 – Pointers");

        // 6. Published week becomes visible to enrolled student; Draft weeks remain hidden
        var studentWeeks = academicWorkService.studentWorks(student, labId);
        assertThat(studentWeeks).hasSize(1);
        assertThat(((Number) studentWeeks.getFirst().get("id")).longValue()).isEqualTo(week1Id);
        var studentResources = academicWorkService.listResources(student, week1Id);
        assertThat(studentResources).hasSize(1);
        long resId = ((Number) studentResources.getFirst().get("id")).longValue();
        assertThat(academicWorkService.downloadResource(student, resId).filename()).isEqualTo("pointers-manual.docx");

        // Student submits code + PDF
        var codeFile = new MockMultipartFile("files", "main.c", "text/plain", "int main(){return 0;}".getBytes(StandardCharsets.UTF_8));
        var pdfFile = new MockMultipartFile("files", "report.pdf", "application/pdf", "%PDF-1.4\n%test".getBytes(StandardCharsets.UTF_8));
        academicWorkService.submit(student, week1Id, List.of(codeFile, pdfFile));

        // 7. Deletion is blocked once submissions exist
        assertThatThrownBy(() -> academicWorkService.deleteWeek(teacher, labId, week1Id))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("submissions");

        // 8. Unpublishing hides week & resources from student while preserving submissions
        academicWorkService.unpublishWeek(teacher, labId, week1Id);
        assertThat(academicWorkService.studentWorks(student, labId)).isEmpty();
        assertThatThrownBy(() -> academicWorkService.listResources(student, week1Id))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> academicWorkService.downloadResource(student, resId))
                .isInstanceOf(ResourceNotFoundException.class);
        Integer handinsPreserved = jdbc.queryForObject(
                "SELECT COUNT(*) FROM academic_handins WHERE work_id = :w",
                Map.of("w", week1Id), Integer.class);
        assertThat(handinsPreserved).isEqualTo(1);

        // Clean up uploaded test files via deleteResource; delete Week 12 and recreate it as Week 12
        academicWorkService.deleteResource(teacher, resId);
        academicWorkService.deleteWeek(teacher, labId, week12Id);
        assertThat((List<?>) academicWorkService.lab(teacher, labId).get("weeks")).hasSize(11);
        var recreated12 = academicWorkService.createNextWeek(teacher, labId);
        assertThat(((Number) recreated12.get("week")).intValue()).isEqualTo(12);
        assertThat((List<?>) academicWorkService.lab(teacher, labId).get("weeks")).hasSize(12);
    }
}
