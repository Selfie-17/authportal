package com.selva.authportal.controller;

import com.selva.authportal.security.CustomUserDetails;
import com.selva.authportal.service.SelfLearningService;
import com.selva.authportal.service.SelfLearningTutorService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/student/self-learning")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('STUDENT', 'TEACHER', 'ADMIN')")
public class SelfLearningController {

    private final SelfLearningService selfLearningService;
    private final SelfLearningTutorService tutorService;

    public record PreferenceRequest(String preferredLanguage) {}

    @GetMapping("/progress")
    public Map<String, Object> getProgress(@AuthenticationPrincipal CustomUserDetails principal) {
        return selfLearningService.getProgress(principal.getUser());
    }

    @PutMapping("/progress")
    public Map<String, Object> saveProgress(
            @AuthenticationPrincipal CustomUserDetails principal,
            @RequestBody SelfLearningService.ProgressInput input
    ) {
        return selfLearningService.saveProgress(principal.getUser(), input);
    }

    @PutMapping("/preferences")
    public Map<String, Object> savePreferences(
            @AuthenticationPrincipal CustomUserDetails principal,
            @RequestBody PreferenceRequest request
    ) {
        return selfLearningService.savePreferences(principal.getUser(), request.preferredLanguage());
    }

    @PostMapping("/tutor")
    public SelfLearningTutorService.TutorResponse askTutor(
            @AuthenticationPrincipal CustomUserDetails principal,
            @RequestBody SelfLearningTutorService.TutorRequest request) {
        return tutorService.ask(principal.getUser().getId(), request);
    }
}
