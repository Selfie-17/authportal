package com.selva.authportal.controller;

import com.selva.authportal.service.ContextEvaluations;
import com.selva.authportal.service.LabEvaluationService;
import com.selva.authportal.service.V3Evaluations;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.util.Map;

/** Dedicated workstation token enforced by SecurityConfig, plus a per-claim lease. */
@RestController
@RequestMapping("/api/analysis-worker")
@RequiredArgsConstructor
public class AnalysisWorkerController {
    /** Hands jobs of V1 and V2 on to LabEvaluationService. */
    private final V3Evaluations jobs;
    private final ContextEvaluations v0;

    public record Failure(Map<String,Object> timing) {}

    @PostMapping("/claim")
    public ResponseEntity<?> claim() {
        var next=jobs.claim();
        return next==null ? ResponseEntity.noContent().build() :
                ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(next);
    }

    @PostMapping("/{id}/download")
    public ResponseEntity<StreamingResponseBody> download(@PathVariable String id,
            @RequestHeader("X-Job-Lease") String lease) {
        var body=jobs.download(id,lease);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(MediaType.parseMediaType("application/zip")).body(body);
    }

    @PostMapping("/{id}/heartbeat")
    public void heartbeat(@PathVariable String id,@RequestHeader("X-Job-Lease") String lease,
                          @RequestBody(required=false) LabEvaluationService.Progress progress) {
        jobs.heartbeat(id,lease,progress);
    }

    @PostMapping("/{id}/complete")
    public void complete(@PathVariable String id,@RequestHeader("X-Job-Lease") String lease,
                         @RequestBody LabEvaluationService.ResultBatch result) {
        jobs.complete(id,lease,result);
    }

    @PostMapping("/{id}/fail")
    public void fail(@PathVariable String id,@RequestHeader("X-Job-Lease") String lease,@RequestBody(required=false) Failure failure) {
        jobs.fail(id,lease,failure==null ? null : failure.timing());
    }

    // The questions of evaluator v0. The names are the ones that analyser/portal_agent.py lets through.

    @PostMapping("/{id}/v0/find-record")
    public Map<String,Object> findRecord(@PathVariable String id,@RequestHeader("X-Job-Lease") String lease,@RequestBody ContextEvaluations.Record asked) {
        return v0.findRecord(id,lease,asked);
    }

    @PostMapping("/{id}/v0/save-record")
    public Map<String,Object> saveRecord(@PathVariable String id,@RequestHeader("X-Job-Lease") String lease,@RequestBody ContextEvaluations.Record read) {
        return v0.saveRecord(id,lease,read);
    }

    @PostMapping("/{id}/v0/prepare")
    public Map<String,Object> prepare(@PathVariable String id,@RequestHeader("X-Job-Lease") String lease,@RequestBody ContextEvaluations.Preparation week) {
        return v0.prepare(id,lease,week);
    }

    @PostMapping("/{id}/v0/vectors")
    public Map<String,Object> vectors(@PathVariable String id,@RequestHeader("X-Job-Lease") String lease,@RequestBody ContextEvaluations.Vectors week) {
        return v0.saveVectors(id,lease,week);
    }

    @PostMapping("/{id}/v0/search")
    public Map<String,Object> search(@PathVariable String id,@RequestHeader("X-Job-Lease") String lease,@RequestBody ContextEvaluations.Search asked) {
        return v0.search(id,lease,asked);
    }

    @PostMapping("/{id}/v0/context")
    public Map<String,Object> context(@PathVariable String id,@RequestHeader("X-Job-Lease") String lease,@RequestBody ContextEvaluations.Question asked) {
        return v0.context(id,lease,asked);
    }

    @ExceptionHandler(LabEvaluationService.LeaseExpired.class)
    public ResponseEntity<?> expired() {
        return ResponseEntity.status(409).body(Map.of("message","Job no longer available."));
    }
}
