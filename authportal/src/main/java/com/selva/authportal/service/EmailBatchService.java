package com.selva.authportal.service;

import com.selva.authportal.dto.*;
import com.selva.authportal.email.EmailSendResult;
import com.selva.authportal.email.EmailService;
import com.selva.authportal.exception.ConflictException;
import com.selva.authportal.exception.ResourceNotFoundException;
import com.selva.authportal.model.*;
import com.selva.authportal.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Slf4j
@Service
@RequiredArgsConstructor
public class EmailBatchService {

    private final EmailBatchRepository batchRepository;
    private final EmailBatchRecipientRepository recipientRepository;
    private final EmailAutomationConfigRepository automationConfigRepository;
    private final ReportEmailService reportEmailService;
    private final EmailService emailService;
    private final EmailRecipients recipients;
    private final EmailDeliveries deliveries;
    private final EmailWorker worker;
    private final AuditService audit;
    private final LabReportMails labReports;

    /** Students with a report for one week and term, limited to the teacher's own classes. */
    public BatchPreviewResponse previewBatch(BatchPreviewRequest request, User actor) {
        EmailRecipients.Filter filter = filter(request.getWeek(), request.getSessionYear(), request.getSemester(),
                request.getCourseId(), request.getBranch(), request.getYear(), request.getSection(), null);
        Map<Long, String> subjects = recipients.subjectNames(filter.sessionYear(), filter.semester());
        List<BatchRecipientPreviewDTO> list = recipients.candidates(filter, actor).stream()
                .map(c -> preview(c, filter, subjects.get(c.courseId()))).toList();
        return BatchPreviewResponse.builder()
                .totalStudents((int) list.stream().map(BatchRecipientPreviewDTO::getStudentId).distinct().count())
                .readyCount(count(list, "Ready"))
                .missingReportsCount(count(list, "Missing Report"))
                .missingEmailsCount(count(list, "Missing Email"))
                .alreadySentCount(count(list, "Already Sent"))
                .recipients(list)
                .build();
    }

    private static int count(List<BatchRecipientPreviewDTO> list, String status) {
        return (int) list.stream().filter(r -> status.equals(r.getStatus())).count();
    }

    private static BatchRecipientPreviewDTO preview(EmailRecipients.Candidate c, EmailRecipients.Filter filter, String subject) {
        EmailRecipients.Person person = c.person();
        boolean hasEmail = person.email() != null;
        String status = !c.hasReport() ? "Missing Report" : !hasEmail ? "Missing Email"
                : c.conflict() ? "Conflicting Marks" : c.sent() ? "Already Sent" : "Ready";
        return BatchRecipientPreviewDTO.builder()
                .studentId(person.studentId()).name(person.name()).email(person.email())
                .year(person.year()).branch(person.branch()).section(person.section())
                .courseId(c.courseId()).subject(subject).conflict(c.conflict()).semester(filter.semester()).sessionYear(filter.sessionYear())
                .hasReport(c.hasReport()).hasEmail(hasEmail).alreadySent(c.sent())
                .status(status).eligible(c.hasReport() && hasEmail && !c.conflict())
                .build();
    }

    static EmailRecipients.Filter filter(String week, Integer sessionYear, Integer semester, Long courseId,
                                                 String branch, String year, String section, String studentId) {
        return new EmailRecipients.Filter(EvaluationService.normalizeWeek(week).displayName(),
                sessionYear != null ? sessionYear : AcademicScope.latestSessionYear(EvaluationService.resolveSemester(semester)),
                EvaluationService.resolveSemester(semester), courseId, any(branch), any(year), any(section), studentId);
    }

    static String any(String value) {
        return value == null || value.isBlank() || "ALL".equalsIgnoreCase(value.trim()) ? null : value.trim();
    }

    /** Stores the batch, then sends it in the background. Nobody is ever selected implicitly. */
    public EmailBatchResponse sendBatch(BatchSendRequest request, User actor) {
        if (request.getSelectedStudentIds() == null || request.getSelectedStudentIds().isEmpty()) {
            throw new IllegalArgumentException("Select at least one student.");
        }
        EmailRecipients.Filter filter = filter(request.getWeek(), request.getSessionYear(), request.getSemester(),
                request.getCourseId(), request.getBranch(), request.getYear(), request.getSection(), null);
        Set<String> selected = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        request.getSelectedStudentIds().forEach(id -> selected.add(id.trim()));

        List<EmailRecipients.Candidate> ready = recipients.candidates(filter, actor).stream()
                .filter(c -> selected.contains(c.person().studentId()) && c.hasReport() && c.person().email() != null).toList();
        Set<String> unknown = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        unknown.addAll(selected);
        ready.forEach(c -> unknown.remove(c.person().studentId()));
        if (!unknown.isEmpty()) {
            throw new IllegalArgumentException(unknown.size() + " of the selected students have no report or official email address"
                    + " for this week and term. Nothing was sent.");
        }
        List<String> conflicts = ready.stream().filter(EmailRecipients.Candidate::conflict).map(c -> c.person().studentId()).distinct().toList();
        if (!conflicts.isEmpty()) {
            throw new ConflictException(conflicts.size() + " of the selected students have marks for this week in an evaluation report"
                    + " and in a lab submission (" + String.join(", ", conflicts.stream().limit(5).toList())
                    + (conflicts.size() > 5 ? " and more" : "") + "). Compare them on the marks page first. Nothing was sent.");
        }
        long repeated = ready.stream().filter(EmailRecipients.Candidate::sent).count();
        if (repeated > 0 && !request.isForceResend()) {
            throw new ConflictException(repeated + " of the selected reports were already sent. Confirm that you want to send them again."
                    + " Nothing was sent.");
        }

        String subject = request.getSubject() != null && !request.getSubject().isBlank() ? request.getSubject().trim()
                : "[RGUKT Lab Portal] " + filter.week() + " Evaluation Report";
        EmailBatch saved = deliveries.open(EmailDeliveries.batch("REPORT", actor, subject, filter.week())
                        .academicYear(filter.year()).branch(filter.branch()).section(filter.section())
                        .sessionYear(filter.sessionYear()).semester(filter.semester()).courseId(filter.courseId())
                        .provider(request.getProvider() != null ? request.getProvider() : "all")
                        .reportFormat(request.getReportFormat() != null ? request.getReportFormat() : "html")
                        .customMessage(request.getCustomMessage()).build(),
                new ArrayList<>(ready.stream().map(c -> EmailBatchRecipient.builder().studentId(c.person().studentId())
                        .courseId(c.courseId()).email(c.person().email()).build()).toList()), request.isForceResend());
        audit.done("EMAIL_BATCH_STARTED", "EMAIL_BATCH", saved.getId(), "recipients " + ready.size());
        startWorker(saved.getId());
        return mapToBatchResponse(saved, false);
    }

    /** Sends the student reports of one lab week in the background. When one of them is not possible, nothing is sent. */
    public EmailBatchResponse sendLabReports(User actor, long workId, LabReportMails.Order order) {
        if (order == null || order.studentIds() == null || order.studentIds().isEmpty()) {
            throw new IllegalArgumentException("Select at least one student.");
        }
        String message = order.message() == null || order.message().isBlank() ? null : order.message().strip();
        if (message != null && message.length() > 2000) throw new IllegalArgumentException("Shorten the message to 2000 characters.");
        var week = labReports.students(actor, workId);
        Set<String> selected = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        order.studentIds().forEach(id -> selected.add(id.trim()));
        var ready = week.students().stream().filter(s -> selected.contains(s.studentId()) && s.problem() == null).toList();
        if (ready.size() < selected.size()) {
            throw new ConflictException((selected.size() - ready.size()) + " of the selected students cannot get a report now."
                    + " Reload the list. Nothing was sent.");
        }
        long repeated = ready.stream().filter(s -> "SENT".equals(s.mail())).count();
        if (repeated > 0 && !order.again()) {
            throw new ConflictException(repeated + " of the selected reports were already sent. Confirm that you want to send them again."
                    + " Nothing was sent.");
        }
        EmailBatch saved = deliveries.open(EmailDeliveries.batch("REPORT", actor,
                                "[RGUKT Lab Portal] " + week.subject() + " Week " + week.week() + " report", "Week " + week.week())
                        .academicYear(week.year()).branch(week.branch()).section(week.section())
                        .sessionYear(week.sessionYear()).semester(week.semester()).courseId(week.courseId())
                        .provider("all").reportFormat(LabReportMails.FORMAT).customMessage(message).build(),
                new ArrayList<>(ready.stream().map(s -> EmailBatchRecipient.builder().studentId(s.studentId())
                        .courseId(week.courseId()).email(s.email()).build()).toList()), order.again());
        audit.done("EMAIL_BATCH_STARTED", "EMAIL_BATCH", saved.getId(), "work " + workId + ", recipients " + ready.size());
        startWorker(saved.getId());
        return mapToBatchResponse(saved, false);
    }

    private void startWorker(Long batchId) {
        try {
            worker.start(batchId);
        } catch (org.springframework.core.task.TaskRejectedException e) {
            log.warn("email_batch_delayed batchId={}", batchId); // stored, and resumed by the worker's timer
        }
    }

    /** Sends the failed emails of a batch again. */
    public EmailBatchResponse retryFailed(Long batchId, User actor) {
        EmailBatch batch = ownBatch(batchId, actor);
        requireRetryable(batch);
        List<EmailBatchRecipient> failed = recipientRepository.findByBatchIdAndStatus(batchId, EmailDeliveries.FAILED);
        if (failed.isEmpty()) {
            throw new IllegalArgumentException("This batch has no failed emails.");
        }
        requireStillTaught(batch, failed, actor);
        Set<Long> delivered = deliveries.deliveredSince(batchId);
        failed = failed.stream().filter(r -> !delivered.contains(r.getId())).toList();
        if (failed.isEmpty()) {
            throw new ConflictException("These reports were already sent in the meantime. Nothing was sent.");
        }
        deliveries.requeue(batch, failed);
        audit.done("EMAIL_BATCH_RETRIED", "EMAIL_BATCH", batchId, "recipients " + failed.size());
        startWorker(batchId);
        return mapToBatchResponse(ownBatch(batchId, actor), true);
    }

    /** Sends one failed email again with the same report, term and subject. */
    public EmailBatchRecipientDTO retryRecipient(Long recipientId, User actor) {
        EmailBatchRecipient recipient = recipientRepository.findById(recipientId)
                .orElseThrow(() -> new ResourceNotFoundException("This email was not found."));
        EmailBatch batch = ownBatch(recipient.getBatch().getId(), actor);
        requireRetryable(batch);
        if (!EmailDeliveries.FAILED.equals(recipient.getStatus())) {
            throw new ConflictException("Only a failed email can be sent again.");
        }
        if (deliveries.deliveredSince(batch.getId()).contains(recipientId)) {
            throw new ConflictException("This report was already sent in the meantime.");
        }
        var request = EmailWorker.request(batch, recipient);
        // Rights and content are checked before the record changes.
        var prepared = reportEmailService.prepare(request, recipient.getEmail(), actor);
        if (deliveries.requeue(batch, List.of(recipient)) == 0) {
            throw new ConflictException("This email is already being sent again.");
        }
        try {
            deliveries.deliver(recipientId, prepared::message);
            audit.done("EMAIL_RETRIED", "EMAIL_BATCH", batch.getId(), null);
        } catch (RuntimeException e) {
            audit.failed("EMAIL_RETRIED", "EMAIL_BATCH", batch.getId(), null); // the reason is in the history
        }
        return mapRecipient(recipientRepository.findById(recipientId).orElseThrow());
    }

    /** Classes can change between a batch and its repetition. */
    private void requireStillTaught(EmailBatch batch, List<EmailBatchRecipient> failed, User actor) {
        if (!TeacherAccessService.isLimited(actor) || !"REPORT".equals(batch.getKind())) return;
        for (EmailBatchRecipient recipient : failed) {
            var request = EmailWorker.request(batch, recipient);
            if (LabReportMails.FORMAT.equals(batch.getReportFormat())) {
                reportEmailService.prepare(request, recipient.getEmail(), actor); // refuses a class of somebody else
                continue;
            }
            boolean taught = recipients.candidates(new EmailRecipients.Filter(EvaluationService.normalizeWeek(batch.getWeek()).displayName(),
                            request.getSessionYear(), request.getSemester(), request.getCourseId(), null, null, null, recipient.getStudentId()), actor)
                    .stream().anyMatch(EmailRecipients.Candidate::hasReport);
            if (!taught) throw new AccessDeniedException("You no longer teach some of these students. Nothing was sent.");
        }
    }

    private static void requireRetryable(EmailBatch batch) {
        if (!"REPORT".equals(batch.getKind()) && !"TEST".equals(batch.getKind())) {
            throw new ConflictException("The content of this email is not kept. Upload the file again to send it.");
        }
    }

    /** Teachers only reach what they sent themselves. */
    private EmailBatch ownBatch(Long batchId, User actor) {
        EmailBatch batch = batchRepository.findById(batchId)
                .orElseThrow(() -> new ResourceNotFoundException("This email batch was not found."));
        if (TeacherAccessService.isLimited(actor) && !actor.getEmail().equalsIgnoreCase(batch.getCreatedBy())) {
            throw new AccessDeniedException("You can only open emails that you sent.");
        }
        return batch;
    }

    private static String sender(User actor) {
        return TeacherAccessService.isLimited(actor) ? actor.getEmail() : null;
    }

    /** The latest emails, for callers that do not ask for a page. */
    @Transactional(readOnly = true)
    public List<EmailHistoryItemDTO> getEmailHistory(User actor) {
        return getEmailHistoryPage(0, 500, false, "", actor).items();
    }

    @Transactional(readOnly = true)
    public EmailHistoryPageResponse getEmailHistoryPage(int page, int size, boolean failedOnly, String query, User actor) {
        var found = recipientRepository.findHistoryPage(sender(actor), failedOnly, query.trim().toLowerCase(Locale.ROOT),
                PageRequest.of(page, size));
        Map<String, String> names = new HashMap<>();
        if (!found.isEmpty()) {
            recipients.people(found.stream().map(r -> r.getStudentId().toUpperCase(Locale.ROOT)).distinct().toList(),
                    AcademicScope.currentSessionYear(), AcademicScope.currentSemester())
                    .values().forEach(person -> names.put(person.studentId(), person.name()));
        }
        return new EmailHistoryPageResponse(mapEmailHistory(found.getContent(), names), found.getTotalElements());
    }

    private List<EmailHistoryItemDTO> mapEmailHistory(List<EmailBatchRecipient> recipients, Map<String, String> names) {
        List<EmailHistoryItemDTO> items = new ArrayList<>();
        for (EmailBatchRecipient r : recipients) {
            String subject = (r.getBatch() != null && r.getBatch().getSubject() != null)
                    ? r.getBatch().getSubject()
                    : "Lab Evaluation Report";
            String studentName = names.getOrDefault(r.getStudentId().toUpperCase(Locale.ROOT), r.getStudentId());

            items.add(EmailHistoryItemDTO.builder()
                    .id(r.getId())
                    .batchId(r.getBatch() != null ? r.getBatch().getId() : null)
                    .studentId(r.getStudentId())
                    .studentName(studentName)
                    .email(r.getEmail())
                    .subject(subject)
                    .status(shown(r.getStatus()))
                    .messageId(r.getMessageId())
                    .errorMessage(r.getErrorMessage())
                    .sentAt(r.getSentAt())
                    .retryCount(r.getRetryCount())
                    .build());
        }

        return items;
    }

    /** Sends a copy of one report to a tester. It never counts as delivered to the student. */
    public EmailSendResult sendTestReport(TestEmailRequest request, User actor) {
        if (request.getStudentId() == null || request.getStudentId().isBlank()) {
            throw new IllegalArgumentException("Enter the student ID whose report should be used for the test.");
        }
        String address = request.getTestRecipientEmail().trim();
        if (TeacherAccessService.isLimited(actor) && !address.equalsIgnoreCase(actor.getEmail())) {
            throw new AccessDeniedException("Test emails can only be sent to your own address.");
        }
        String provider = request.getProvider();
        return reportEmailService.send(StudentReportEmailRequest.builder()
                .studentId(request.getStudentId().trim())
                .week(request.getWeek())
                .provider(provider == null || "all".equalsIgnoreCase(provider) ? null : provider)
                .reportFormat(request.getReportFormat())
                .customMessage("[TEST] " + (request.getCustomMessage() != null ? request.getCustomMessage() : ""))
                .build(), recipients.person(request.getStudentId()), address, "TEST", actor);
    }

    /** Counts single emails: everyone's for administrators, their own for teachers. */
    @Transactional(readOnly = true)
    public EmailStatisticsResponse getStatistics(User actor) {
        var totals = batchRepository.totals(sender(actor), EmailDeliveries.startOfToday());
        return EmailStatisticsResponse.builder()
                .emailsSentToday(totals.getSentToday())
                .pendingEmails(totals.getPending())
                .successfullySent(totals.getSent())
                .failedEmails(totals.getFailed())
                .todayLocallyTrackedCount(totals.getSentToday())
                .capacityNote("Standard Gmail accounts allow ~500 emails/day; Google Workspace accounts allow up to 2,000 emails/day.")
                .configured(emailService.isConfigured())
                .senderEmail(emailService.getSenderEmail())
                .senderName(emailService.getSenderName())
                .build();
    }

    @Transactional(readOnly = true)
    public List<EmailBatchResponse> getBatches(User actor) {
        String sender = sender(actor);
        return (sender == null ? batchRepository.findTop200ByOrderByCreatedAtDesc()
                : batchRepository.findTop200ByCreatedByOrderByCreatedAtDesc(sender)).stream()
                .map(b -> mapToBatchResponse(b, false)).toList();
    }

    @Transactional(readOnly = true)
    public EmailBatchResponse getBatchDetails(Long batchId, User actor) {
        return mapToBatchResponse(ownBatch(batchId, actor), true);
    }

    /**
     * Gets current email automation config.
     */
    @Transactional(readOnly = true)
    public EmailAutomationDTO getAutomationConfig() {
        EmailAutomationConfig config = automationConfigRepository.findFirstByOrderByIdAsc()
                .orElse(EmailAutomationConfig.builder().enabled(false).build());

        return EmailAutomationDTO.builder()
                .id(config.getId())
                .enabled(config.getEnabled())
                .triggerType(config.getTriggerType())
                .academicYear(config.getAcademicYear())
                .branch(config.getBranch())
                .section(config.getSection())
                .week(config.getWeek())
                .sessionYear(config.getSessionYear())
                .semester(config.getSemester())
                .courseId(config.getCourseId())
                .reportFormat(config.getReportFormat())
                .provider(config.getProvider())
                .updatedBy(config.getUpdatedBy())
                .updatedAt(config.getUpdatedAt())
                .build();
    }

    /**
     * Saves email automation configuration.
     */
    @Transactional
    public EmailAutomationDTO saveAutomationConfig(EmailAutomationDTO dto, String adminEmail) {
        EmailAutomationConfig config = automationConfigRepository.findFirstByOrderByIdAsc()
                .orElse(new EmailAutomationConfig());

        config.setEnabled(dto.getEnabled() != null ? dto.getEnabled() : false);
        config.setTriggerType(dto.getTriggerType() != null ? dto.getTriggerType() : "ON_FEEDBACK_SAVED");
        config.setAcademicYear(dto.getAcademicYear());
        config.setBranch(dto.getBranch());
        config.setSection(dto.getSection());
        config.setWeek(dto.getWeek());
        config.setSessionYear(dto.getSessionYear());
        config.setSemester(dto.getSemester());
        config.setCourseId(dto.getCourseId());
        config.setReportFormat(dto.getReportFormat() != null ? dto.getReportFormat() : "html");
        config.setProvider(dto.getProvider() != null ? dto.getProvider() : "all");
        config.setUpdatedBy(adminEmail);

        EmailAutomationConfig saved = automationConfigRepository.save(config);
        audit.done("EMAIL_AUTOMATION_CHANGED", "EMAIL_AUTOMATION", saved.getId(), "enabled " + saved.getEnabled());

        return EmailAutomationDTO.builder()
                .id(saved.getId())
                .enabled(saved.getEnabled())
                .triggerType(saved.getTriggerType())
                .academicYear(saved.getAcademicYear())
                .branch(saved.getBranch())
                .section(saved.getSection())
                .week(saved.getWeek())
                .sessionYear(saved.getSessionYear())
                .semester(saved.getSemester())
                .courseId(saved.getCourseId())
                .reportFormat(saved.getReportFormat())
                .provider(saved.getProvider())
                .updatedBy(saved.getUpdatedBy())
                .updatedAt(saved.getUpdatedAt())
                .build();
    }

    private static EmailBatchRecipientDTO mapRecipient(EmailBatchRecipient r) {
        return EmailBatchRecipientDTO.builder()
                .id(r.getId())
                .studentId(r.getStudentId())
                .email(r.getEmail())
                .status(shown(r.getStatus()))
                .messageId(r.getMessageId())
                .errorMessage(r.getErrorMessage())
                .sentAt(r.getSentAt())
                .retryCount(r.getRetryCount())
                .build();
    }

    /** The pages know PENDING, SENT, FAILED and RETRYING. */
    private static String shown(String status) {
        return EmailDeliveries.SENDING.equals(status) ? EmailDeliveries.PENDING : status;
    }

    private EmailBatchResponse mapToBatchResponse(EmailBatch b, boolean includeRecipients) {
        List<EmailBatchRecipientDTO> recDTOs = new ArrayList<>();
        if (includeRecipients) {
            List<EmailBatchRecipient> recs = recipientRepository.findByBatchIdOrderByIdAsc(b.getId());
            for (EmailBatchRecipient r : recs) {
                recDTOs.add(mapRecipient(r));
            }
        }

        return EmailBatchResponse.builder()
                .id(b.getId())
                .academicYear(b.getAcademicYear())
                .branch(b.getBranch())
                .section(b.getSection())
                .week(b.getWeek())
                .subject(b.getSubject())
                .provider(b.getProvider())
                .reportFormat(b.getReportFormat())
                .customMessage(b.getCustomMessage())
                .totalRecipients(b.getTotalRecipients())
                .sentCount(b.getSentCount())
                .failedCount(b.getFailedCount())
                .pendingCount(b.getPendingCount())
                .status(b.getStatus())
                .createdBy(b.getCreatedBy())
                .createdAt(b.getCreatedAt())
                .completedAt(b.getCompletedAt())
                .recipients(recDTOs)
                .build();
    }
}
