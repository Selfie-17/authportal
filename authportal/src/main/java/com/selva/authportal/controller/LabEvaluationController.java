package com.selva.authportal.controller;

import com.selva.authportal.security.CustomUserDetails;
import com.selva.authportal.service.AiExportService;
import com.selva.authportal.service.EvaluationExportService;
import com.selva.authportal.service.LabEvaluationService;
import com.selva.authportal.service.V3Evaluations;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/academics/ai-evaluations")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class LabEvaluationController {
    private final LabEvaluationService jobs;
    private final V3Evaluations v3;
    private final EvaluationExportService evaluations;
    private final com.selva.authportal.service.EvaluationVersions versions;
    private final com.selva.authportal.service.ContextGraphService graph;

    public record Rerun(List<LabEvaluationService.StudentSelection> students, String evaluator) {}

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

    /** The evaluators and the one that is chosen by default. */
    @GetMapping("/versions")
    public Map<String,Object> versions() { return versions.list(); }

    public record LinkDecision(String status) {}

    /** Confirms or refuses a relationship that v0 found between a week and a concept. */
    @PostMapping("/relationships/{linkId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void relationship(@AuthenticationPrincipal CustomUserDetails principal, @PathVariable long linkId, @RequestBody LinkDecision decision) {
        graph.decide(principal.getUser(), linkId, decision.status());
    }

    public record ControlRequest(LabEvaluationService.Control action, List<String> ids) {}

    /** Pauses, continues or cancels evaluations that are not finished. */
    @PostMapping("/control")
    public Map<String,Object> control(@AuthenticationPrincipal CustomUserDetails principal, @RequestBody ControlRequest request) {
        return jobs.control(principal.getUser(), request.action(), request.ids());
    }

    @GetMapping("/student-statuses")
    public ResponseEntity<?> studentStatuses(@AuthenticationPrincipal CustomUserDetails principal,
                                             @RequestParam long workId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(jobs.studentStatuses(principal.getUser(), workId));
    }

    @PostMapping("/{id}/retry-failed")
    public ResponseEntity<?> retryFailed(@AuthenticationPrincipal CustomUserDetails principal, @PathVariable String id) {
        try {
            return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(v3.isV3(principal.getUser(), id)
                    ? v3.retry(principal.getUser(), id, null) : jobs.retryFailed(principal.getUser(), id));
        } catch (LabEvaluationService.DuplicateEvaluationException ex) {
            return ResponseEntity.status(409).body(Map.of("message", ex.getMessage(), "code", "DUPLICATE_ACTIVE_EVALUATION"));
        }
    }

    /** V3 only: read a record again, evaluate it again, or whatever a student needs. The body chooses students and "OCR" or "EVALUATION". */
    @PostMapping("/{id}/retry")
    public ResponseEntity<?> retry(@AuthenticationPrincipal CustomUserDetails principal, @PathVariable String id,
                                   @RequestBody(required = false) V3Evaluations.Selection selection) {
        try {
            return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(v3.retry(principal.getUser(), id, selection));
        } catch (LabEvaluationService.DuplicateEvaluationException ex) {
            return ResponseEntity.status(409).body(Map.of("message", ex.getMessage(), "code", "DUPLICATE_ACTIVE_EVALUATION"));
        }
    }

    /** V3 only: the state, the times and the retries of every student. */
    @GetMapping("/{id}/progress")
    public ResponseEntity<?> progress(@AuthenticationPrincipal CustomUserDetails principal, @PathVariable String id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(v3.progress(principal.getUser(), id));
    }

    /** V3 only: what Gemini read in one record. */
    @GetMapping("/{id}/extraction")
    public ResponseEntity<?> extraction(@AuthenticationPrincipal CustomUserDetails principal, @PathVariable String id,
                                        @RequestParam long workId, @RequestParam String studentId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(v3.extraction(principal.getUser(), id, workId, studentId));
    }

    /** Measured times and failures of finished evaluations, for each version. */
    @GetMapping("/comparison")
    public ResponseEntity<?> comparison(@AuthenticationPrincipal CustomUserDetails principal) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(v3.comparison(principal.getUser()));
    }

    /** Without students everyone in the job is evaluated again. Without an evaluator the default one is used. */
    @PostMapping("/{id}/force-rerun")
    public ResponseEntity<?> forceRerun(@AuthenticationPrincipal CustomUserDetails principal, @PathVariable String id,
                                        @RequestBody(required = false) Rerun rerun) {
        try {
            return ResponseEntity.accepted().cacheControl(CacheControl.noStore())
                    .body(jobs.forceRerun(principal.getUser(), id,
                            rerun == null ? null : rerun.students(), rerun == null ? null : rerun.evaluator()));
        } catch (LabEvaluationService.DuplicateEvaluationException ex) {
            return ResponseEntity.status(409).body(Map.of("message", ex.getMessage(), "code", "DUPLICATE_ACTIVE_EVALUATION"));
        }
    }

    /** ZIP with evaluations, OCR text, report pages, all files that the students handed in, and the lab manual of each week. */
    @PostMapping("/export")
    public ResponseEntity<StreamingResponseBody> export(@AuthenticationPrincipal CustomUserDetails principal,
                                                        @RequestBody EvaluationExportService.ExportRequest request) {
        var archive = evaluations.prepare(principal.getUser(), request);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("application/zip"))
                .header("Content-Disposition", ContentDisposition.attachment()
                        .filename(archive.filename(), StandardCharsets.UTF_8).build().toString())
                .header("Cache-Control", "private, no-store").header("X-Accel-Buffering", "no")
                .body(archive::write);
    }

    /** When this job was created, started and finished, and what happened for each submission. */
    @GetMapping("/{id}/times")
    public ResponseEntity<?> times(@AuthenticationPrincipal CustomUserDetails principal, @PathVariable String id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(jobs.times(principal.getUser(), id));
    }

    /** The faculty page, the student page or the OCR text of one report, as text. */
    @GetMapping("/{id}/report")
    public ResponseEntity<?> reportPage(@AuthenticationPrincipal CustomUserDetails principal, @PathVariable String id,
                                        @RequestParam long workId, @RequestParam String studentId, @RequestParam String view) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(jobs.reportPage(principal.getUser(), id, workId, studentId, view));
    }

    @GetMapping("/{id}")
    public ResponseEntity<?> detail(@AuthenticationPrincipal CustomUserDetails principal,@PathVariable String id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(jobs.detail(principal.getUser(),id));
    }
}
