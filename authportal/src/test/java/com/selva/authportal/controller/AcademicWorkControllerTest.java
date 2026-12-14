package com.selva.authportal.controller;

import com.selva.authportal.model.AuthProvider;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import com.selva.authportal.security.CustomUserDetails;
import com.selva.authportal.security.JwtService;
import com.selva.authportal.service.AcademicWorkService;
import com.selva.authportal.service.StorageService;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class AcademicWorkControllerTest {
    private final AcademicWorkService service = mock(AcademicWorkService.class);
    private final JwtService jwt = new JwtService("academic-test-key-that-is-more-than-32-characters", 60_000);
    private final AcademicWorkController controller = new AcademicWorkController(service, mock(StorageService.class), jwt);
    private final User student = User.builder().id(1L).email("n240001@rguktn.ac.in").role(Role.STUDENT)
            .authProvider(AuthProvider.LOCAL).build();

    @Test
    void rejectsPasswordOnlySessionsBeforeLookingUpRosterWork() {
        var principal = new CustomUserDetails(student);
        assertThatThrownBy(() -> controller.studentLabs(principal, "Bearer " + jwt.generateToken(student)))
                .isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(service);
    }

    @Test
    void allowsVerifiedOAuthSessionForAnExistingPasswordAccount() {
        controller.studentLabs(new CustomUserDetails(student), "Bearer " + jwt.generateToken(student, true));
        verify(service).studentLabs(student);
    }
}
