package com.selva.authportal.controller;

import com.selva.authportal.exception.GlobalExceptionHandler;
import com.selva.authportal.model.AuthProvider;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import com.selva.authportal.security.CustomUserDetails;
import com.selva.authportal.security.JwtService;
import com.selva.authportal.service.AcademicWorkService;
import com.selva.authportal.service.StorageService;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AcademicWorkControllerTest {
    private final AcademicWorkService service = mock(AcademicWorkService.class);
    private final com.selva.authportal.service.AiDraftReviewService drafts = mock(com.selva.authportal.service.AiDraftReviewService.class);
    private final JwtService jwt = new JwtService("academic-test-key-that-is-more-than-32-characters", 60_000);
    private final AcademicWorkController controller = new AcademicWorkController(service, mock(com.selva.authportal.service.AcademicAdminService.class), mock(com.selva.authportal.service.OfficialMarks.class),
            drafts, mock(StorageService.class), jwt);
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

    @Test
    void returnsBadRequestWhenWeekIdIsNotNumeric() throws Exception {
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
        mockMvc.perform(get("/api/academics/weeks/undefined/history")
                        .header("Authorization", "Bearer " + jwt.generateToken(student, true)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
        verifyNoInteractions(service);
    }

    @Test
    void aDraftIsRejectedWithoutMarksOrConfirmation() throws Exception {
        var principal = new CustomUserDetails(student);
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
        try {
            MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new GlobalExceptionHandler())
                .setCustomArgumentResolvers(new org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver()).build()
                .perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/academics/faculty/weeks/7/ai-drafts/N240001")
                        .header("Authorization", "Bearer " + jwt.generateToken(student, true)).contentType("application/json")
                        .content("{\"jobId\":\"j\",\"decision\":\"REJECTED\",\"note\":\"Page 2\"}"))
                .andExpect(status().isNoContent());
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
        verify(drafts).decide(any(), eq(7L), eq("N240001"), argThat(d -> "REJECTED".equals(d.decision()) && "Page 2".equals(d.note())));
    }

    @Test
    void returnsHistoryForValidNumericWeekId() {
        when(service.history(student, 42L, null)).thenReturn(List.of());
        List<java.util.Map<String, Object>> result = controller.history(
                new CustomUserDetails(student),
                "Bearer " + jwt.generateToken(student, true),
                42L,
                null
        );
        assertThat(result).isEmpty();
        verify(service).history(student, 42L, null);
    }

    @Test
    void downloadsAllWeekMaterialsAsZipWithOriginalFilenames() throws Exception {
        StorageService storage = mock(StorageService.class);
        AcademicWorkController zipController = new AcademicWorkController(service, mock(com.selva.authportal.service.AcademicAdminService.class), mock(com.selva.authportal.service.OfficialMarks.class),
            mock(com.selva.authportal.service.AiDraftReviewService.class), storage, jwt);
        when(service.resourceZip(student, 10L)).thenReturn(List.of(
                new AcademicWorkService.Download("key-1", "README.md"),
                new AcademicWorkService.Download("key-2", "Week_1_OOPS_Lab_Manual.pdf")
        ));
        when(storage.openStream("key-1")).thenReturn(new ByteArrayInputStream("# Lab 1".getBytes(StandardCharsets.UTF_8)));
        when(storage.openStream("key-2")).thenReturn(new ByteArrayInputStream("%PDF-1.4".getBytes(StandardCharsets.UTF_8)));

        var response = zipController.downloadAllResources(
                new CustomUserDetails(student),
                "Bearer " + jwt.generateToken(student, true),
                10L
        );
        var out = new java.io.ByteArrayOutputStream();
        response.getBody().writeTo(out);

        var entries = new java.util.LinkedHashMap<String, String>();
        try (var zis = new ZipInputStream(new ByteArrayInputStream(out.toByteArray()))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entries.put(entry.getName(), new String(zis.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        assertThat(entries).containsEntry("README.md", "# Lab 1");
        assertThat(entries).containsEntry("Week_1_OOPS_Lab_Manual.pdf", "%PDF-1.4");
    }
}
