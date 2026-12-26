package com.selva.authportal.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.selva.authportal.model.AuthProvider;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import com.selva.authportal.security.CustomUserDetails;
import com.selva.authportal.service.SelfLearningService;
import com.selva.authportal.service.SelfLearningTutorService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class SelfLearningControllerTest {

    private final SelfLearningService service = mock(SelfLearningService.class);
    private final SelfLearningTutorService tutorService = new SelfLearningTutorService(new ObjectMapper(), new com.selva.authportal.service.TutorUsage(5, 50, 2000));
    private final SelfLearningController controller = new SelfLearningController(service, tutorService);
    private final User student = User.builder().id(7L).email("n240001@rguktn.ac.in").role(Role.STUDENT)
            .authProvider(AuthProvider.LOCAL).build();

    @Test
    void loadsAndSavesStudentProgressUsingAuthenticatedActor() {
        var principal = new CustomUserDetails(student);
        when(service.getProgress(student)).thenReturn(Map.of("preferredLanguage", "en", "topics", List.of()));

        Map<String, Object> result = controller.getProgress(principal);
        assertThat(result).containsEntry("preferredLanguage", "en");
        verify(service).getProgress(student);

        var input = new SelfLearningService.ProgressInput("c", 1, true, 3, "0,1", null);
        controller.saveProgress(principal, input);
        verify(service).saveProgress(student, input);
    }

    @Test
    void returnsGracefulOfflineReplyWhenTutorProviderIsNotConfigured() {
        var resp = controller.askTutor(new CustomUserDetails(student), new SelfLearningTutorService.TutorRequest(
                "C Programming", "C", "Introduction", "en", "Part 1", "What is a program?", List.of()
        ));
        assertThat(resp.configured()).isFalse();
        assertThat(resp.reply()).contains("not configured");
    }
}
