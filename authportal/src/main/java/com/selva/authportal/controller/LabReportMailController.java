package com.selva.authportal.controller;

import com.selva.authportal.dto.EmailBatchResponse;
import com.selva.authportal.security.CustomUserDetails;
import com.selva.authportal.service.EmailBatchService;
import com.selva.authportal.service.EmailDeliveries;
import com.selva.authportal.service.LabReportMails;
import com.selva.authportal.service.ReportEmailService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/** Sends the student reports of AI evaluations, one week of one class at a time. Progress and repetition are those of every email batch. */
@RestController
@RequestMapping("/api/email/lab-reports")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('TEACHER', 'ADMIN')")
public class LabReportMailController {

    private final LabReportMails reports;
    private final EmailBatchService batches;
    private final ReportEmailService emails;
    private final EmailDeliveries deliveries;

    /** Classes with the weeks that have reports: a teacher's own classes, or every class with a report for administrators. */
    @GetMapping
    public List<LabReportMails.LabClass> classes(@AuthenticationPrincipal CustomUserDetails principal) {
        return reports.classes(principal.getUser());
    }

    /** The evaluated students of one week, and how many emails can still be sent today. */
    @GetMapping("/{workId}")
    public Map<String, Object> students(@AuthenticationPrincipal CustomUserDetails principal, @PathVariable long workId) {
        return Map.of("week", reports.students(principal.getUser(), workId),
                "leftToday", deliveries.leftToday(principal.getUser().getEmail()));
    }

    /** The email as the student would get it. Nothing is sent. */
    @GetMapping("/{workId}/{studentId}")
    public Map<String, Object> preview(@AuthenticationPrincipal CustomUserDetails principal, @PathVariable long workId, @PathVariable String studentId) {
        return emails.previewLabReport(principal.getUser(), workId, studentId);
    }

    @PostMapping("/{workId}")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public EmailBatchResponse send(@AuthenticationPrincipal CustomUserDetails principal, @PathVariable long workId, @RequestBody LabReportMails.Order order) {
        return batches.sendLabReports(principal.getUser(), workId, order);
    }
}
