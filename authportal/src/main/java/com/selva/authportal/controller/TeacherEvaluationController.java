package com.selva.authportal.controller;

import com.selva.authportal.dto.*;
import com.selva.authportal.model.User;
import com.selva.authportal.security.CustomUserDetails;
import com.selva.authportal.service.EvaluationService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import com.selva.authportal.web.StreamingFileResponses;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;

/**
 * Controller exposing endpoints for Teacher Evaluation Spreadsheet Table,
 * JSON upload processing, detailed student reports, and teacher feedback.
 */
@Slf4j
@RestController
@RequestMapping("/api/teacher/evaluations")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('TEACHER', 'ADMIN')")
public class TeacherEvaluationController {

    private final EvaluationService evaluationService;

    /**
     * Uploads and processes an evaluation JSON file (multipart/form-data) with optional provider.
     * Restricted strictly to administrators.
     */
    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<EvaluationUploadResponse> uploadEvaluationFile(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "provider", required = false) String provider,
            @RequestParam(value = "semester", required = false) Integer semester,
            @RequestParam(value = "sessionYear", required = false) Integer sessionYear,
            @RequestParam(value = "courseId", required = false) Long courseId
    ) throws IOException {
        EvaluationUploadResponse response = evaluationService.processJsonUpload(file, provider, semester, sessionYear, courseId);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    /**
     * Directly posts an evaluation JSON string (application/json) with optional provider and semester.
     * Restricted strictly to administrators.
     */
    @PostMapping(value = "/upload-json", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<EvaluationUploadResponse> uploadEvaluationJson(
            @RequestBody String jsonContent,
            @RequestParam(value = "provider", required = false) String provider,
            @RequestParam(value = "semester", required = false) Integer semester,
            @RequestParam(value = "sessionYear", required = false) Integer sessionYear,
            @RequestParam(value = "courseId", required = false) Long courseId
    ) throws IOException {
        EvaluationUploadResponse response = evaluationService.processJsonString(jsonContent, provider, semester, sessionYear, courseId);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    /** The subjects of one term, for the import form. */
    @GetMapping("/subjects")
    @PreAuthorize("hasRole('ADMIN')")
    public java.util.List<TeacherEvaluationGridResponse.SubjectOption> subjects(
            @AuthenticationPrincipal UserDetails principal, @RequestParam int sessionYear, @RequestParam int semester) {
        return evaluationService.subjects(sessionYear, semester, actor(principal));
    }

    /**
     * Fetches the dynamic evaluation table grid (all dynamic weeks, all dynamic students, and cells).
     */
    @GetMapping("/grid")
    public ResponseEntity<TeacherEvaluationGridResponse> getEvaluationGrid(
            @AuthenticationPrincipal UserDetails principal,
            @RequestParam(value = "semester", required = false) Integer semester,
            @RequestParam(value = "sessionYear", required = false) Integer sessionYear,
            @RequestParam(value = "courseId", required = false) Long courseId
    ) {
        return ResponseEntity.ok(evaluationService.getEvaluationGrid(semester, sessionYear, courseId, actor(principal)));
    }

    /**
     * Fetches the single-student detailed report for a specific Student ID, Week, optional Provider, and optional Semester.
     */
    @GetMapping("/report")
    public ResponseEntity<SingleStudentReportResponse> getStudentReport(
            @AuthenticationPrincipal UserDetails principal,
            @RequestParam("studentId") String studentId,
            @RequestParam("week") String week,
            @RequestParam(value = "provider", required = false) String provider,
            @RequestParam(value = "semester", required = false) Integer semester,
            @RequestParam(value = "sessionYear", required = false) Integer sessionYear,
            @RequestParam(value = "courseId", required = false) Long courseId
    ) {
        return ResponseEntity.ok(evaluationService.getStudentReport(
                studentId, week, provider, semester, sessionYear, courseId, actor(principal)));
    }

    /**
     * Streams the student's uploaded PDF lab report for inline browser viewing.
     * Uses the authoritative mapping: Student + Week + Section -> Submission -> SubmissionFile(PDF_REPORT) -> Backblaze B2.
     */
    @GetMapping("/pdf")
    public ResponseEntity<StreamingResponseBody> getStudentPdf(
            @AuthenticationPrincipal UserDetails principal,
            @RequestParam("studentId") String studentId,
            @RequestParam("week") String week,
            @RequestParam(value = "semester", required = false) Integer semester,
            @RequestParam(value = "sessionYear", required = false) Integer sessionYear,
            @RequestParam(value = "courseId", required = false) Long courseId
    ) {
        com.selva.authportal.service.SubmissionService.DownloadableFile downloadable =
                evaluationService.loadStudentPdf(studentId, week, semester, sessionYear, courseId, actor(principal));
        return StreamingFileResponses.from(downloadable, false);
    }

    /**
     * Saves or updates teacher feedback (Reviewed: Yes/No, feedback text) for a Student ID and Week.
     */
    @PostMapping("/feedback")
    public ResponseEntity<TeacherFeedbackResponse> saveTeacherFeedback(
            @AuthenticationPrincipal UserDetails principal,
            @Valid @RequestBody TeacherFeedbackRequest request
    ) {
        User user = actor(principal);
        return ResponseEntity.ok(evaluationService.saveFeedback(request, user.getEmail(), user));
    }

    /**
     * Updates the awarded marks/score for a student evaluation report.
     * Accessible by TEACHER and ADMIN roles.
     */
    @PatchMapping("/score")
    public ResponseEntity<SingleStudentReportResponse> updateScore(
            @AuthenticationPrincipal UserDetails principal,
            @Valid @RequestBody ScoreUpdateRequest request
    ) {
        User user = actor(principal);
        return ResponseEntity.ok(evaluationService.updateScore(request, user.getEmail(), user));
    }

    /**
     * Deletes a student's evaluation report for a specific week (optionally provider-scoped), or all reports if week is not specified.
     */
    @DeleteMapping("/report")
    public ResponseEntity<ApiResponse> deleteStudentReport(
            @AuthenticationPrincipal UserDetails principal,
            @RequestParam("studentId") String studentId,
            @RequestParam(value = "week", required = false) String week,
            @RequestParam(value = "provider", required = false) String provider,
            @RequestParam(value = "semester", required = false) Integer semester,
            @RequestParam(value = "sessionYear", required = false) Integer sessionYear,
            @RequestParam(value = "courseId", required = false) Long courseId
    ) {
        User user = actor(principal);
        if (week != null && !week.trim().isEmpty()) {
            evaluationService.deleteStudentReport(studentId, week, provider, semester, sessionYear, courseId, user);
            String msg = "Evaluation report for student " + studentId + " (" + week +
                    (provider != null ? " - " + provider : "") + ") deleted successfully.";
            return ResponseEntity.ok(ApiResponse.builder()
                    .success(true)
                    .message(msg)
                    .build());
        } else {
            evaluationService.deleteAllReportsForStudent(studentId, user);
            return ResponseEntity.ok(ApiResponse.builder()
                    .success(true)
                    .message("All evaluation reports for student " + studentId + " deleted successfully.")
                    .build());
        }
    }

    private static User actor(UserDetails principal) {
        if (principal instanceof CustomUserDetails custom) return custom.getUser();
        throw new org.springframework.security.access.AccessDeniedException("Sign in again to continue.");
    }
}
