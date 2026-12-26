package com.selva.authportal.controller;

import com.selva.authportal.security.CustomUserDetails;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.RequestParam;
import com.selva.authportal.dto.CompilerRunRequest;
import com.selva.authportal.dto.CompilerRunResponse;
import com.selva.authportal.service.CompilerService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST controller for sandboxed C and Java compilation and execution.
 */
@RestController
@RequestMapping("/api/compiler")
@RequiredArgsConstructor
public class CompilerController {

    private final CompilerService compilerService;
    private final com.selva.authportal.service.CodingAnalyticsService analytics;

    @PostMapping("/run")
    @PreAuthorize("hasAnyRole('STUDENT', 'TEACHER', 'ADMIN')")
    public CompilerRunResponse run(@Valid @RequestBody CompilerRunRequest request,
                                   @RequestParam(value = "session", required = false) String codingSession,
                                   @AuthenticationPrincipal CustomUserDetails principal) {
        CompilerRunResponse result = compilerService.run(request);
        if (principal != null) {
            analytics.recordRun(principal.getUser(), codingSession, request.getLanguage(), request.getEntryFile(), result);
        }
        return result;
    }
}
