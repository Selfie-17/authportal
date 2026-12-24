package com.selva.authportal.controller;

import com.selva.authportal.security.CustomUserDetails;
import com.selva.authportal.service.AiExportService;
import com.selva.authportal.service.LabEvaluationService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/academics/ai-evaluations")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class LabEvaluationController {
    private final LabEvaluationService jobs;

    @PostMapping
    public ResponseEntity<?> submit(@AuthenticationPrincipal CustomUserDetails principal,
                                    @RequestBody LabEvaluationService.Request request) {
        try {
            return ResponseEntity.accepted().cacheControl(CacheControl.noStore())
                    .body(jobs.enqueue(principal.getUser(),request));
        } catch (AiExportService.StaleExportException ex) {
            return ResponseEntity.status(409).body(Map.of("message",ex.getMessage(),"code","STALE_PREVIEW"));
        } catch (LabEvaluationService.DuplicateEvaluationException ex) {
            return ResponseEntity.status(409).body(Map.of("message",ex.getMessage(),"code","DUPLICATE_ACTIVE_EVALUATION"));
        }
    }

    @GetMapping
    public ResponseEntity<?> list(@AuthenticationPrincipal CustomUserDetails principal) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(jobs.list(principal.getUser()));
    }

    @GetMapping("/student-statuses")
    public ResponseEntity<?> studentStatuses(@AuthenticationPrincipal CustomUserDetails principal,
                                             @RequestParam long workId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(jobs.studentStatuses(principal.getUser(), workId));
    }

    @PostMapping("/{id}/retry-failed")
    public ResponseEntity<?> retryFailed(@AuthenticationPrincipal CustomUserDetails principal, @PathVariable String id) {
        try {
            return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(jobs.retryFailed(principal.getUser(), id));
        } catch (LabEvaluationService.DuplicateEvaluationException ex) {
            return ResponseEntity.status(409).body(Map.of("message", ex.getMessage(), "code", "DUPLICATE_ACTIVE_EVALUATION"));
        }
    }

    @GetMapping("/{id}")
    public ResponseEntity<?> detail(@AuthenticationPrincipal CustomUserDetails principal,@PathVariable String id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(jobs.detail(principal.getUser(),id));
    }
}
