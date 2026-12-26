package com.selva.authportal.service;

import com.selva.authportal.dto.StudentReportEmailRequest;
import com.selva.authportal.model.EmailBatch;
import com.selva.authportal.model.EmailBatchRecipient;
import com.selva.authportal.repository.EmailBatchRecipientRepository;
import com.selva.authportal.repository.EmailBatchRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Sends stored batches in the background and picks up unfinished ones after a restart. */
@Slf4j
@Component
@RequiredArgsConstructor
public class EmailWorker {

    private final EmailBatchRepository batches;
    private final EmailBatchRecipientRepository recipients;
    private final EmailDeliveries deliveries;
    private final ReportEmailService reports;
    private final Set<Long> running = ConcurrentHashMap.newKeySet();

    @Async("emailBatchExecutor")
    public void start(Long batchId) {
        run(batchId);
    }

    void run(Long batchId) {
        if (!running.add(batchId)) return;
        try {
            EmailBatch batch = batches.findById(batchId).orElse(null);
            if (batch == null) return;
            int sent = 0;
            int failed = 0;
            // Asked again after each round, so emails requeued meanwhile are not left behind.
            for (List<Long> ids = deliveries.waiting(batchId); !ids.isEmpty(); ids = deliveries.waiting(batchId)) for (Long id : ids) {
                EmailBatchRecipient recipient = recipients.findById(id).orElse(null);
                if (recipient == null) continue;
                try {
                    if (deliveries.deliver(id, () -> reports.prepare(request(batch, recipient), recipient.getEmail(), null).message()) != null) sent++;
                } catch (RuntimeException e) {
                    failed++; // already stored with its reason
                }
                Thread.sleep(250); // stay below Gmail's sending rate
            }
            log.info("email_batch_finished batchId={} sent={} failed={}", batchId, sent, failed);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); // the rest stays PENDING and is resumed later
        } finally {
            running.remove(batchId);
        }
    }

    static StudentReportEmailRequest request(EmailBatch batch, EmailBatchRecipient recipient) {
        return StudentReportEmailRequest.builder()
                .studentId(recipient.getStudentId())
                .week(batch.getWeek())
                // Older batches have no term; they belong to the one in which they were sent.
                .semester(batch.getSemester() != null ? batch.getSemester() : AcademicScope.semesterOf(batch.getCreatedAt()))
                .sessionYear(batch.getSessionYear() != null ? batch.getSessionYear() : AcademicScope.sessionYearOf(batch.getCreatedAt()))
                .courseId(recipient.getCourseId() != null ? recipient.getCourseId() : batch.getCourseId())
                .provider("all".equalsIgnoreCase(batch.getProvider()) || "single".equalsIgnoreCase(batch.getProvider()) ? null : batch.getProvider())
                .reportFormat(batch.getReportFormat())
                .customMessage(batch.getCustomMessage())
                .build();
    }

    @Scheduled(initialDelayString = "${app.mail.resume-ms:60000}", fixedDelayString = "${app.mail.resume-ms:60000}")
    public void resume() {
        deliveries.closeInterrupted();
        deliveries.unfinishedReportBatches().forEach(this::run);
    }
}
