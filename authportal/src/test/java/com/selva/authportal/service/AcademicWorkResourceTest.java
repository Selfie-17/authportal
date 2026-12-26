package com.selva.authportal.service;

import com.selva.authportal.exception.ResourceNotFoundException;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.UserRepository;
import com.selva.authportal.testsupport.LabFixture;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class AcademicWorkResourceTest {

    private static final AcademicScope SCOPE = new AcademicScope(2098, 2, "CSE");

    @Autowired
    private AcademicWorkService academicWorkService;

    @Autowired
    private AcademicAdminService academicAdminService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private NamedParameterJdbcTemplate jdbc;

    @Test
    void shouldEnforceTeacherAndStudentSectionAuthorizationForWeek1Resources() throws Exception {
        var fixture = new LabFixture(academicWorkService, academicAdminService, userRepository, jdbc);
        User assigned = fixture.user("Assigned Teacher", "assigned-teacher@rguktn.ac.in", Role.TEACHER);
        User unassigned = fixture.user("Unassigned Teacher", "unassigned-teacher@rguktn.ac.in", Role.TEACHER);
        User sameSection = fixture.student("N980001", SCOPE, "E1", "R1");
        User otherSection = fixture.student("N980002", SCOPE, "E2", "R2");

        long courseId = fixture.course(SCOPE, "Resource Test Lab");
        long labId = fixture.lab(SCOPE, courseId, fixture.section(SCOPE, "E1", "R1"), assigned);
        long workId = fixture.publishedWeek(assigned, labId, 1);

        // Assigned teacher can list and download resources
        var resources = academicWorkService.listResources(assigned, workId);
        assertThat(resources).hasSize(1);
        long manualId = ((Number) resources.getFirst().get("id")).longValue();
        assertThat(academicWorkService.downloadResource(assigned, manualId).filename())
                .isEqualTo("Week_1_Manual.pdf");

        // Unassigned teacher cannot
        assertThatThrownBy(() -> academicWorkService.listResources(unassigned, workId))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> academicWorkService.deleteResource(unassigned, manualId))
                .isInstanceOf(ResourceNotFoundException.class);

        // Student in that section can list and download; a student elsewhere cannot
        assertThat(academicWorkService.listResources(sameSection, workId)).hasSize(1);
        assertThat(academicWorkService.downloadResource(sameSection, manualId).filename())
                .isEqualTo("Week_1_Manual.pdf");
        assertThatThrownBy(() -> academicWorkService.listResources(otherSection, workId))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> academicWorkService.downloadResource(otherSection, manualId))
                .isInstanceOf(ResourceNotFoundException.class);

        // Reject executable disguised as .c and invalid PDF signature
        var fakeExe = new MockMultipartFile("files", "evil.c", "text/plain", new byte[]{'M', 'Z', 0x00});
        assertThatThrownBy(() -> academicWorkService.uploadResources(assigned, workId, List.of(fakeExe), "SOURCE_CODE", null))
                .isInstanceOf(IllegalArgumentException.class);

        var fakePdf = new MockMultipartFile("files", "bad.pdf", "application/pdf", "not-a-pdf".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> academicWorkService.uploadResources(assigned, workId, List.of(fakePdf), "LAB_MANUAL", null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
