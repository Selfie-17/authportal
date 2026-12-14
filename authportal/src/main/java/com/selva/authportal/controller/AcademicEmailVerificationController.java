package com.selva.authportal.controller;

import com.selva.authportal.dto.AuthResponse;
import com.selva.authportal.security.CustomUserDetails;
import com.selva.authportal.service.AcademicEmailVerificationService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/academics/student/email-verification")
@PreAuthorize("hasRole('STUDENT')")
@RequiredArgsConstructor
public class AcademicEmailVerificationController {
    private final AcademicEmailVerificationService verification;

    record Code(String code) {}

    @PostMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void send(@AuthenticationPrincipal CustomUserDetails principal, @RequestHeader("Authorization") String auth) {
        verification.send(principal.getUser(), auth.substring(7).trim());
    }

    @PostMapping("/confirm")
    public AuthResponse confirm(@AuthenticationPrincipal CustomUserDetails principal, @RequestHeader("Authorization") String auth,
                                @RequestBody Code input) {
        return verification.verify(principal.getUser(), auth.substring(7).trim(), input.code());
    }
}
