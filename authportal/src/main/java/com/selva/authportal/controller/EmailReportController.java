package com.selva.authportal.controller;

import com.selva.authportal.dto.*;
import com.selva.authportal.email.EmailSendRequest;
import com.selva.authportal.email.EmailSendResult;
import com.selva.authportal.service.EmailBatchService;
import com.selva.authportal.service.ReportEmailService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import com.selva.authportal.security.CustomUserDetails;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * Controller providing REST endpoints for emailing evaluation reports (individual, batches, tests, custom files)
 * to students and academic faculty via Gmail SMTP.
 */
@Slf4j
@RestController
@RequestMapping("/api/email")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('TEACHER', 'ADMIN')")
public class EmailReportController {

    private final ReportEmailService reportEmailService;
    private final EmailBatchService emailBatchService;
    private final com.selva.authportal.service.AutomaticEmails automaticEmails;
    private final com.selva.authportal.service.ZipReportEmailService zipReportEmailService;
    private final com.selva.authportal.email.GmailRestApiService gmailRestApiService;

    /**
     * Checks if Gmail SMTP is configured and ready to dispatch emails.
     */
    @GetMapping("/status")
    public ResponseEntity<EmailStatusResponse> getStatus() {
        return ResponseEntity.ok(reportEmailService.getStatus());
    }

    /**
     * Generic email send endpoint for single or customized emails.
     */
    @PostMapping("/send")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<EmailSendResult> sendGenericEmail(
            @AuthenticationPrincipal CustomUserDetails principal,
            @Valid @RequestBody EmailSendRequest request
    ) {
        EmailSendResult result = reportEmailService.sendFile(request, principal.getUser());
        return ResponseEntity.ok(result);
    }

    /**
     * Sends an evaluated student report (HTML, Gemini JSON, Ollama JSON, or all) to student's email.
     */
    @PostMapping("/send-student-report")
    public ResponseEntity<EmailSendResult> sendStudentReport(
            @AuthenticationPrincipal CustomUserDetails principal,
            @Valid @RequestBody StudentReportEmailRequest request
    ) {
        EmailSendResult result = reportEmailService.sendStudentReportEmail(request, principal.getUser());
        return ResponseEntity.ok(result);
    }

    /**
     * Triggers asynchronous dispatch of an email batch.
     */
    @PostMapping(path = {"/send-batch", "/batch/send"})
    public ResponseEntity<EmailBatchResponse> sendBatch(
            @AuthenticationPrincipal CustomUserDetails principal,
            @Valid @RequestBody BatchSendRequest request
    ) {
        EmailBatchResponse response = emailBatchService.sendBatch(request, principal.getUser());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(response);
    }

    /**
     * Retrieves flat email history (all individual sent, failed, and retrying emails).
     */
    @GetMapping(value = "/history", params = "!page")
    public ResponseEntity<List<EmailHistoryItemDTO>> getHistory(@AuthenticationPrincipal CustomUserDetails principal) {
        return ResponseEntity.ok(emailBatchService.getEmailHistory(principal.getUser()));
    }

    @GetMapping(value = "/history", params = "page")
    public ResponseEntity<EmailHistoryPageResponse> getHistoryPage(
            @AuthenticationPrincipal CustomUserDetails principal,
            @RequestParam("page") int page,
            @RequestParam(value = "size", defaultValue = "20") int size,
            @RequestParam(value = "failedOnly", defaultValue = "false") boolean failedOnly,
            @RequestParam(value = "query", defaultValue = "") String query
    ) {
        if (page < 0 || size < 1 || size > 100 || (long) page * size > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Invalid email history page or size. Page size must be between 1 and 100.");
        }
        return ResponseEntity.ok(emailBatchService.getEmailHistoryPage(page, size, failedOnly, query, principal.getUser()));
    }

    /**
     * Retries sending a specific failed email by recipient record ID.
     */
    @PostMapping("/retry/{id}")
    public ResponseEntity<EmailBatchRecipientDTO> retryEmailById(@AuthenticationPrincipal CustomUserDetails principal, @PathVariable("id") Long id) {
        return ResponseEntity.ok(emailBatchService.retryRecipient(id, principal.getUser()));
    }

    /**
     * Uploads and emails any arbitrary HTML file or JSON evaluation report directly to any recipient.
     */
    @PostMapping(value = "/send-custom-file", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<EmailSendResult> sendCustomFileReport(
            @AuthenticationPrincipal CustomUserDetails principal,
            @RequestParam("file") MultipartFile file,
            @RequestParam("recipientEmail") String recipientEmail,
            @RequestParam(value = "subject", required = false) String subject,
            @RequestParam(value = "message", required = false) String message
    ) throws IOException {
        EmailSendResult result = reportEmailService.sendCustomReportEmail(file, recipientEmail, subject, message, principal.getUser());
        return ResponseEntity.status(HttpStatus.OK).body(result);
    }

    /**
     * Sends raw content (HTML or JSON string) as an attached email document.
     */
    @PostMapping(value = "/send-raw", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<EmailSendResult> sendRawReport(
            @AuthenticationPrincipal CustomUserDetails principal,
            @RequestBody Map<String, String> payload
    ) {
        String recipientEmail = payload.get("recipientEmail");
        String subject = payload.get("subject");
        String filename = payload.get("filename");
        String content = payload.get("content");
        String message = payload.get("message");

        EmailSendResult result = reportEmailService.sendRawContentEmail(recipientEmail, subject, filename, content, message, principal.getUser());
        return ResponseEntity.ok(result);
    }

    /**
     * Sends a real test email via Gmail SMTP to verify configuration and rendering.
     */
    @PostMapping("/test-report")
    public ResponseEntity<EmailSendResult> sendTestReport(
            @AuthenticationPrincipal CustomUserDetails principal,
            @Valid @RequestBody TestEmailRequest request
    ) {
        EmailSendResult result = emailBatchService.sendTestReport(request, principal.getUser());
        return ResponseEntity.ok(result);
    }

    /**
     * Previews candidate recipients for a batch email operation.
     */
    @PostMapping("/batch/preview")
    public ResponseEntity<BatchPreviewResponse> previewBatch(
            @AuthenticationPrincipal CustomUserDetails principal,
            @Valid @RequestBody BatchPreviewRequest request
    ) {
        BatchPreviewResponse response = emailBatchService.previewBatch(request, principal.getUser());
        return ResponseEntity.ok(response);
    }

    /**
     * Lists all email batches with summary counts and status.
     */
    @GetMapping("/batches")
    public ResponseEntity<List<EmailBatchResponse>> getBatches(@AuthenticationPrincipal CustomUserDetails principal) {
        return ResponseEntity.ok(emailBatchService.getBatches(principal.getUser()));
    }

    /**
     * Retrieves detailed information and recipient records for a specific batch.
     */
    @GetMapping("/batches/{batchId}")
    public ResponseEntity<EmailBatchResponse> getBatchDetails(@AuthenticationPrincipal CustomUserDetails principal, @PathVariable("batchId") Long batchId) {
        return ResponseEntity.ok(emailBatchService.getBatchDetails(batchId, principal.getUser()));
    }

    /**
     * Retries failed recipient deliveries in a batch.
     */
    @PostMapping("/batches/{batchId}/retry")
    public ResponseEntity<EmailBatchResponse> retryBatchFailed(@AuthenticationPrincipal CustomUserDetails principal, @PathVariable("batchId") Long batchId) {
        return ResponseEntity.ok(emailBatchService.retryFailed(batchId, principal.getUser()));
    }

    /**
     * Retrieves dashboard KPI metrics.
     */
    @GetMapping("/statistics")
    public ResponseEntity<EmailStatisticsResponse> getStatistics(@AuthenticationPrincipal CustomUserDetails principal) {
        return ResponseEntity.ok(emailBatchService.getStatistics(principal.getUser()));
    }

    /**
     * Retrieves automated report sending configuration.
     */
    @GetMapping("/automation")
    public ResponseEntity<EmailAutomationDTO> getAutomationConfig() {
        return ResponseEntity.ok(emailBatchService.getAutomationConfig());
    }

    /**
     * Saves automated report sending configuration.
     */
    @PostMapping("/automation")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<EmailAutomationDTO> saveAutomationConfig(
            @AuthenticationPrincipal CustomUserDetails principal,
            @RequestBody EmailAutomationDTO dto
    ) {
        return ResponseEntity.ok(emailBatchService.saveAutomationConfig(dto, principal.getUser().getEmail()));
    }

    /** Automatic emails that wait or failed. */
    @GetMapping("/automation/queue")
    @PreAuthorize("hasRole('ADMIN')")
    public java.util.Map<String, Object> automaticEmails(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return automaticEmails.open(page, size);
    }

    @PostMapping("/automation/queue/{id}/retry")
    @PreAuthorize("hasRole('ADMIN')")
    @org.springframework.web.bind.annotation.ResponseStatus(org.springframework.http.HttpStatus.ACCEPTED)
    public void retryAutomaticEmail(@org.springframework.web.bind.annotation.PathVariable long id) {
        automaticEmails.retry(id);
    }

    /** Reads an uploaded ZIP of student HTML reports and lists what it contains. */
    @PostMapping(path = "/reports-zip/parse", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ZipReportsParseResponse> parseZipReports(
            @AuthenticationPrincipal CustomUserDetails principal,
            @RequestParam("file") MultipartFile file
    ) {
        return ResponseEntity.ok(zipReportEmailService.parseZipReports(file, principal.getUser()));
    }

    /**
     * Sends student HTML reports extracted from a ZIP archive directly via Gmail SMTP.
     * Supports both real student delivery and safe testing mode with a targetOverrideEmail.
     */
    @PostMapping(path = "/reports-zip/send", consumes = {MediaType.MULTIPART_FORM_DATA_VALUE})
    public ResponseEntity<ZipReportsSendResponse> sendZipReports(
            @AuthenticationPrincipal CustomUserDetails principal,
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "year", required = false) String year,
            @RequestParam("week") String week,
            @RequestParam(value = "section", required = false) String section,
            @RequestParam(value = "facultyMessage", required = false) String facultyMessage,
            @RequestParam(value = "targetOverrideEmail", required = false) String targetOverrideEmail,
            @RequestParam(value = "selectedStudentIds", required = false) List<String> selectedStudentIds
    ) {
        ZipReportsSendRequest request = ZipReportsSendRequest.builder()
                .year(year)
                .week(week)
                .section(section)
                .facultyMessage(facultyMessage)
                .targetOverrideEmail(targetOverrideEmail)
                .selectedStudentIds(selectedStudentIds)
                .build();

        ZipReportsSendResponse response = zipReportEmailService.sendZipReports(request, file, principal.getUser());
        return ResponseEntity.ok(response);
    }

    /** Starts connecting the Gmail account that sends all emails. Administrators only. */
    @GetMapping("/oauth/connect-url")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Map<String, String>> getOAuthConnectUrl(
            @AuthenticationPrincipal CustomUserDetails principal, @RequestParam("redirectUri") String redirectUri) {
        return ResponseEntity.ok(Map.of("url", gmailRestApiService.buildAuthorizationUrl(redirectUri, principal.getUser())));
    }

    /** Finishes connecting. The state must be the one given to the same administrator a few minutes ago. */
    @PostMapping("/oauth/exchange-code")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Map<String, Object>> exchangeOAuthCode(
            @AuthenticationPrincipal CustomUserDetails principal,
            @RequestBody Map<String, String> body
    ) {
        return ResponseEntity.ok(gmailRestApiService.exchangeAuthorizationCode(
                body.get("code"), body.get("redirectUri"), body.get("state"), principal.getUser()));
    }

    /**
     * Checks Gmail REST API OAuth authorization status.
     */
    @GetMapping("/oauth/status")
    public ResponseEntity<Map<String, Object>> getOAuthStatus() {
        boolean configured = gmailRestApiService.isConfigured();
        String email = gmailRestApiService.getConnectedEmail();
        return ResponseEntity.ok(Map.of(
                "configured", configured,
                "connectedEmail", email != null ? email : "",
                "transport", configured ? "GMAIL_REST_API" : "GMAIL_SMTP",
                "renderFreeTierCompatible", configured
        ));
    }
}
