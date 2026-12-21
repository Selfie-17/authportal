package com.selva.authportal.controller;

import com.selva.authportal.security.CustomUserDetails;
import com.selva.authportal.service.AiExportService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Filtered, versioned (schema_version "2.0") AI Evaluation Export endpoints.
 * Scoped strictly to ADMIN for the initial rollout.
 */
@RestController
@RequestMapping("/api/academics/ai-exports")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class AiExportController {

    private final AiExportService aiExportService;

    @PostMapping("/filters")
    public Map<String, Object> filters(
            @AuthenticationPrincipal CustomUserDetails principal,
            @RequestBody(required = false) AiExportService.FilterRequest request
    ) {
        return aiExportService.options(principal.getUser(), request);
    }

    @PostMapping("/preview")
    public Map<String, Object> preview(
            @AuthenticationPrincipal CustomUserDetails principal,
            @RequestBody(required = false) AiExportService.PreviewRequest request
    ) {
        return aiExportService.preview(principal.getUser(), request);
    }

    @PostMapping("/download")
    public ResponseEntity<?> download(
            @AuthenticationPrincipal CustomUserDetails principal,
            @RequestBody AiExportService.DownloadRequest request
    ) {
        try {
            AiExportService.ExportDescriptor descriptor = aiExportService.prepareDownload(principal.getUser(), request);
            StreamingResponseBody body = output -> aiExportService.streamZip(descriptor.snapshot(), output);
            return ResponseEntity.ok()
                    .contentType(MediaType.parseMediaType("application/zip"))
                    .header("Content-Disposition", ContentDisposition.attachment()
                            .filename(descriptor.filename(), StandardCharsets.UTF_8).build().toString())
                    .header("Cache-Control", "private, no-store")
                    .header("X-Accel-Buffering", "no")
                    .body(body);
        } catch (AiExportService.StaleExportException stale) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("message", stale.getMessage(), "code", "STALE_PREVIEW"));
        }
    }
}
