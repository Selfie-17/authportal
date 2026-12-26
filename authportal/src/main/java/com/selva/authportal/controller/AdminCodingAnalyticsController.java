package com.selva.authportal.controller;

import com.selva.authportal.dto.CodingAnalyticsDto.*;
import com.selva.authportal.security.CustomUserDetails;
import com.selva.authportal.service.CodingAnalyticsService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * ADMIN-only endpoints for inspecting Coding Behaviour Analytics, timelines,
 * code snapshots, and audited exports.
 */
@RestController
@RequestMapping("/api/admin/coding-analytics")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class AdminCodingAnalyticsController {

    private final CodingAnalyticsService analyticsService;

    @GetMapping("/status")
    public TrackingStatusResponse status() {
        return analyticsService.getTrackingStatus();
    }

    @PutMapping("/status")
    public TrackingStatusResponse updateStatus(
            @AuthenticationPrincipal CustomUserDetails principal,
            @RequestBody TrackingStatusRequest request
    ) {
        return analyticsService.setTrackingEnabled(principal.getUser(), request != null && request.isEnabled());
    }

    @GetMapping("/overview")
    public OverviewResponse overview(
            @AuthenticationPrincipal CustomUserDetails principal,
            @RequestParam(required = false) String studentId,
            @RequestParam(required = false) String studentName,
            @RequestParam(required = false) String language,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long fromMs,
            @RequestParam(required = false) Long toMs,
            @RequestParam(required = false) Integer page,
            @RequestParam(defaultValue = "12") int size
    ) {
        if (page != null && (page < 0 || size < 1 || size > 100)) {
            throw new IllegalArgumentException("Invalid page or page size. Page size must be between 1 and 100.");
        }
        return analyticsService.getOverview(principal.getUser(), studentId, studentName, language, status, fromMs, toMs, page, size);
    }

    @GetMapping("/sessions/{sessionId}")
    public SessionDetailResponse sessionDetail(
            @AuthenticationPrincipal CustomUserDetails principal,
            @PathVariable String sessionId
    ) {
        return analyticsService.getSessionDetail(principal.getUser(), sessionId);
    }

    @GetMapping("/sessions/{sessionId}/snapshots/{snapshotSeq}")
    public SnapshotRecord snapshot(
            @AuthenticationPrincipal CustomUserDetails principal,
            @PathVariable String sessionId,
            @PathVariable long snapshotSeq
    ) {
        return analyticsService.getSnapshot(principal.getUser(), sessionId, snapshotSeq);
    }

    @GetMapping("/sessions/{sessionId}/export")
    public ResponseEntity<byte[]> export(
            @AuthenticationPrincipal CustomUserDetails principal,
            @PathVariable String sessionId,
            @RequestParam(defaultValue = "session") String type
    ) {
        byte[] payload = analyticsService.exportSessionData(principal.getUser(), sessionId, type);
        String ext = "events".equalsIgnoreCase(type) ? "jsonl" : "json";
        String filename = "coding-" + type.toLowerCase() + "-" + sessionId + "." + ext;

        HttpHeaders headers = new HttpHeaders();
        headers.setContentDisposition(ContentDisposition.attachment().filename(filename).build());
        headers.setContentType(MediaType.APPLICATION_OCTET_STREAM);

        return ResponseEntity.ok().headers(headers).body(payload);
    }
}
