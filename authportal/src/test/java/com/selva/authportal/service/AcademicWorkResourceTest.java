package com.selva.authportal.service;

import com.selva.authportal.exception.ResourceNotFoundException;
import com.selva.authportal.model.AuthProvider;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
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

    @Autowired
    private AcademicWorkService academicWorkService;

    @Autowired
    private UserRepository userRepository;

    @Test
    void shouldEnforceTeacherAndStudentSectionAuthorizationForWeek1Resources() throws Exception {
        User blessy = userRepository.findByEmail("blessy@rguktn.ac.in").orElseThrow();
        User sampath = userRepository.findByEmail("sampath@rguktn.ac.in").orElseThrow();

        var blessyLabs = academicWorkService.facultyLabs(blessy);
        assertThat(blessyLabs).hasSize(6);
        long dsLabId = ((Number) blessyLabs.getFirst().get("id")).longValue();

        var weeks = (List<?>) academicWorkService.lab(blessy, dsLabId).get("weeks");
        assertThat(weeks).hasSize(1);
        @SuppressWarnings("unchecked")
        long dsWorkId = ((Number) ((java.util.Map<String, Object>) weeks.getFirst()).get("id")).longValue();

        // Assigned teacher can list and download resources
        var resources = academicWorkService.listResources(blessy, dsWorkId);
        assertThat(resources).hasSize(4);
        long manualId = ((Number) resources.getFirst().get("id")).longValue();
        assertThat(academicWorkService.downloadResource(blessy, manualId).filename())
                .isEqualTo("Week_1_DS_Lab_Manual.pdf");

        // Unassigned teacher (Sampath) cannot access Blessy's DS resources
        assertThatThrownBy(() -> academicWorkService.listResources(sampath, dsWorkId))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> academicWorkService.deleteResource(sampath, manualId))
                .isInstanceOf(ResourceNotFoundException.class);

        // Student in that section can list & download; student in another section/year cannot
        User e1Student = User.builder()
                .id(8001L).name("E1 Student").email("n240007@rguktn.ac.in")
                .role(Role.STUDENT).authProvider(AuthProvider.GOOGLE).enabled(true).build();
        User e2Student = User.builder()
                .id(8002L).name("E2 Student").email("n230005@rguktn.ac.in")
                .role(Role.STUDENT).authProvider(AuthProvider.GOOGLE).enabled(true).build();

        assertThat(academicWorkService.listResources(e1Student, dsWorkId)).hasSize(4);
        assertThat(academicWorkService.downloadResource(e1Student, manualId).filename())
                .isEqualTo("Week_1_DS_Lab_Manual.pdf");
        assertThatThrownBy(() -> academicWorkService.listResources(e2Student, dsWorkId))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> academicWorkService.downloadResource(e2Student, manualId))
                .isInstanceOf(ResourceNotFoundException.class);

        // Reject executable disguised as .c and invalid PDF signature
        var fakeExe = new MockMultipartFile("files", "evil.c", "text/plain", new byte[]{'M', 'Z', 0x00});
        assertThatThrownBy(() -> academicWorkService.uploadResources(blessy, dsWorkId, List.of(fakeExe), "SOURCE_CODE", null))
                .isInstanceOf(IllegalArgumentException.class);

        var fakePdf = new MockMultipartFile("files", "bad.pdf", "application/pdf", "not-a-pdf".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> academicWorkService.uploadResources(blessy, dsWorkId, List.of(fakePdf), "LAB_MANUAL", null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
