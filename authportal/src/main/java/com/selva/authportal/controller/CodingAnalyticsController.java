package com.selva.authportal.controller;

import com.selva.authportal.dto.CodingAnalyticsDto.*;
import com.selva.authportal.security.CustomUserDetails;
import com.selva.authportal.service.CodingAnalyticsService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Ingestion-only endpoints for Coding Behaviour Tracking.
 * Authenticated users can only record events/snapshots for their own active sessions
 * and cannot read back raw tracking data.
 */
@RestController
@RequestMapping("/api/coding-analytics/sessions")
@RequiredArgsConstructor
public class CodingAnalyticsController {

    private final CodingAnalyticsService analyticsService;

    @GetMapping("/status")
    @PreAuthorize("hasAnyRole('STUDENT', 'TEACHER', 'ADMIN')")
    public TrackingStatusResponse status() {
        return TrackingStatusResponse.builder()
                .enabled(analyticsService.isTrackingEnabled())
                .build();
    }

    @PostMapping("/start")
    @PreAuthorize("hasAnyRole('STUDENT', 'TEACHER', 'ADMIN')")
    public SessionStartResponse startSession(
            @AuthenticationPrincipal CustomUserDetails principal,
            @Valid @RequestBody SessionStartRequest request
    ) {
        return analyticsService.startSession(principal.getUser(), request);
    }

    @PostMapping("/{sessionId}/events")
    @PreAuthorize("hasAnyRole('STUDENT', 'TEACHER', 'ADMIN')")
    public ResponseEntity<Void> appendEvents(
            @AuthenticationPrincipal CustomUserDetails principal,
            @PathVariable String sessionId,
            @Valid @RequestBody EventBatchRequest request
    ) {
        analyticsService.appendEvents(principal.getUser(), sessionId, request);
        return ResponseEntity.accepted().build();
    }

    @PostMapping("/{sessionId}/snapshots")
    @PreAuthorize("hasAnyRole('STUDENT', 'TEACHER', 'ADMIN')")
    public ResponseEntity<Void> saveSnapshot(
            @AuthenticationPrincipal CustomUserDetails principal,
            @PathVariable String sessionId,
            @Valid @RequestBody SnapshotRequest request
    ) {
        analyticsService.saveSnapshot(principal.getUser(), sessionId, request);
        return ResponseEntity.accepted().build();
    }

    @PostMapping("/{sessionId}/end")
    @PreAuthorize("hasAnyRole('STUDENT', 'TEACHER', 'ADMIN')")
    public ResponseEntity<Void> endSession(
            @AuthenticationPrincipal CustomUserDetails principal,
            @PathVariable String sessionId,
            @RequestBody(required = false) SessionEndRequest request
    ) {
        analyticsService.endSession(principal.getUser(), sessionId, request);
        return ResponseEntity.noContent().build();
    }
}
