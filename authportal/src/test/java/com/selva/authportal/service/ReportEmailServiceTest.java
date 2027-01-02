package com.selva.authportal.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.selva.authportal.dto.EmailStatusResponse;
import com.selva.authportal.dto.SingleStudentReportResponse;
import com.selva.authportal.dto.StudentReportEmailRequest;
import com.selva.authportal.email.EmailSendRequest;
import com.selva.authportal.email.EmailSendResult;
import com.selva.authportal.email.EmailService;
import com.selva.authportal.model.StudentEvaluation;
import com.selva.authportal.repository.EmailBatchRecipientRepository;
import com.selva.authportal.repository.EmailBatchRepository;
import com.selva.authportal.repository.StudentEvaluationRepository;
import com.selva.authportal.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ReportEmailServiceTest {

    @Mock
    private EmailService emailService;

    @Mock
    private EvaluationService evaluationService;

    @Mock
    private EmailRecipients recipients;

    @Mock
    private EmailDeliveries deliveries;

    @Mock
    private LabReportMails labReports;

    @Mock
    private AuditService audit;

    private ReportEmailService reportEmailService;
    private EmailReportHtmlTransformer htmlTransformer;

    @BeforeEach
    void setUp() {
        htmlTransformer = new EmailReportHtmlTransformer();
        reportEmailService = new ReportEmailService(emailService, evaluationService, recipients, deliveries, labReports, htmlTransformer, audit);
    }

    @Test
    @DisplayName("getStatus reflects configured status from Gmail EmailService")
    void testGetStatus() {
        when(emailService.isConfigured()).thenReturn(true);
        when(emailService.getSenderEmail()).thenReturn("faculty@rguktn.ac.in");
        when(emailService.getSenderName()).thenReturn("RGUKT Academic Portal");
        when(emailService.getHost()).thenReturn("smtp.gmail.com");
        when(emailService.getPort()).thenReturn(587);

        EmailStatusResponse status = reportEmailService.getStatus();

        assertThat(status.isConfigured()).isTrue();
        assertThat(status.getProvider()).isEqualTo("GMAIL_SMTP");
        assertThat(status.getHost()).isEqualTo("smtp.gmail.com");
        assertThat(status.getPort()).isEqualTo(587);
        assertThat(status.getSender()).isEqualTo("faculty@rguktn.ac.in");
        assertThat(status.getMessage()).contains("Gmail SMTP (Port 587) is configured");
    }

    @Test
    @DisplayName("sendStudentReportEmail builds attachments and sends via Gmail SMTP")
    void testSendStudentReportEmail() {
        SingleStudentReportResponse mockReport = SingleStudentReportResponse.builder()
                .studentId("N210001")
                .week("Week 1")
                .finalScore("28")
                .grade("A")
                .status("Approved")
                .provider("gemini")
                .modelName("gemini-1.5-pro")
                .assessment("Excellent work")
                .reviewed(true)
                .feedbackText("Well done")
                .build();

        when(evaluationService.getOfficialReport("N210001", "Week 1", "gemini", null, null, null, null))
                .thenReturn(mockReport);

        StudentEvaluation geminiEval = StudentEvaluation.builder()
                .studentId("N210001")
                .week("Week 1")
                .provider("gemini")
                .rawJson("{\"score\": 28}")
                .build();

        when(evaluationService.reportRecords(mockReport))
                .thenReturn(List.of(geminiEval));

        student();
        StudentReportEmailRequest request = StudentReportEmailRequest.builder()
                .studentId("N210001")
                .week("Week 1")
                .provider("gemini")
                .reportFormat("all")
                .customMessage("Great job on your submission!")
                .build();

        EmailSendRequest captured = reportEmailService.prepare(request, "n210001@rguktn.ac.in", null).message();
        assertThat(captured.getTo()).isEqualTo("n210001@rguktn.ac.in");
        assertThat(captured.getSubject()).contains("Week 1 Evaluation Report - N210001");
        assertThat(captured.isHtml()).isTrue();
        assertThat(captured.getBody()).contains("RGUKT Academic Portal");
        assertThat(captured.getBody()).contains("Great job on your submission!");
        assertThat(captured.getAttachments()).hasSize(2);
    }

    @Test
    @DisplayName("Text from a report can never become markup in the email")
    void reportTextIsEscaped() {
        String html = reportEmailService.generateStandaloneHtmlReport(SingleStudentReportResponse.builder()
                .studentId("N210001").week("Week 1").finalScore("<img src=x onerror=alert(1)>").grade("<b>A</b>")
                .status("<script>x</script>").provider("<i>p</i>").objectiveScore("<u>1</u>").assessment("<a>").build());
        assertThat(html).doesNotContain("<img", "<b>A", "<script", "<I>P", "<u>1", "<a>");
    }

    private void student() {
        when(recipients.person("N210001")).thenReturn(
                new EmailRecipients.Person("N210001", "Student One", "n210001@rguktn.ac.in", "CSE", "E2", "1"));
    }
}
