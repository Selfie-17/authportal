package com.selva.authportal.service;

import org.springframework.transaction.annotation.Isolation;
import com.selva.authportal.email.EmailSendRequest;
import com.selva.authportal.email.EmailSendResult;
import com.selva.authportal.email.EmailService;
import com.selva.authportal.exception.ConflictException;
import com.selva.authportal.exception.EmailDeliveryException;
import com.selva.authportal.exception.TooManyRequestsException;
import com.selva.authportal.model.EmailBatch;
import com.selva.authportal.model.EmailBatchRecipient;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.EmailBatchRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Records every email before it is sent and stores each result on its own, so one failure never hides another.
 * No database connection is held while Gmail is working.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EmailDeliveries {

    static final String PENDING = "PENDING";
    static final String SENDING = "SENDING";
    static final String SENT = "SENT";
    static final String FAILED = "FAILED";
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");

    private final NamedParameterJdbcTemplate jdbc;
    private final EmailBatchRepository batches;
    private final EmailService emailService;

    @Value("${app.mail.daily-limit:450}")
    private int dailyLimit = 450;

    @Value("${app.mail.daily-limit-per-sender:300}")
    private int dailyLimitPerSender = 300;

    /** Stores the batch and its waiting recipients. Refuses a report that is already waiting or being sent. */
    @Transactional(isolation = Isolation.READ_COMMITTED) // to see a report that finished while this one waited
    public EmailBatch open(EmailBatch batch, List<EmailBatchRecipient> recipients, boolean repeat) {
        if (!emailService.isConfigured()) {
            throw new EmailDeliveryException("Email is not set up. An administrator must connect a Gmail account first.", null);
        }
        requireQuota(batch.getCreatedBy(), recipients.size());
        for (EmailBatchRecipient recipient : recipients) {
            recipient.setBatch(batch);
            recipient.setStatus(PENDING);
            if ("REPORT".equals(batch.getKind())) {
                recipient.setClaimKey(claimKey(recipient.getStudentId(), batch, recipient.getCourseId()));
            }
        }
        batch.setRecipients(recipients);
        batch.setTotalRecipients(recipients.size());
        batch.setPendingCount(recipients.size());
        batch.setStatus("PROCESSING");
        EmailBatch stored;
        try {
            stored = batches.saveAndFlush(batch);
        } catch (DataIntegrityViolationException e) {
            throw new ConflictException("One of these reports is already being sent. Check the email history before trying again.");
        }
        // Checked while the claim is held, so a report finished a moment ago is noticed as well.
        if ("REPORT".equals(batch.getKind()) && !repeat && jdbc.queryForObject("""
                SELECT COUNT(*) FROM email_batch_recipients mine JOIN email_batches b ON b.id = mine.batch_id
                JOIN email_batch_recipients done ON done.student_id = mine.student_id AND done.status = 'SENT'
                    AND done.course_id <=> mine.course_id AND done.email = mine.email
                JOIN email_batches d ON d.id = done.batch_id AND d.kind = 'REPORT' AND d.week = b.week
                    AND d.session_year = b.session_year AND d.semester = b.semester
                WHERE mine.batch_id = :id
                """, Map.of("id", stored.getId()), Integer.class) > 0) {
            throw new ConflictException("A selected report was already sent. Confirm that you want to send it again.");
        }
        return stored;
    }

    private static String claimKey(String studentId, EmailBatch batch, Long courseId) {
        return String.join("|", studentId.toUpperCase(), batch.getWeek(), String.valueOf(batch.getSessionYear()),
                String.valueOf(batch.getSemester()), String.valueOf(courseId));
    }

    /** Failed reports that reached the student in another way since; sending them again would be a repeat. */
    public java.util.Set<Long> deliveredSince(Long batchId) {
        return new java.util.HashSet<>(jdbc.queryForList("""
                SELECT DISTINCT mine.id FROM email_batch_recipients mine JOIN email_batches b ON b.id = mine.batch_id
                JOIN email_batch_recipients done ON done.student_id = mine.student_id AND done.id <> mine.id
                    AND done.status IN ('SENT', 'SENDING') AND done.course_id <=> mine.course_id AND done.email = mine.email
                    AND done.sent_at >= COALESCE(mine.sent_at, b.created_at)
                JOIN email_batches d ON d.id = done.batch_id AND d.kind = 'REPORT' AND d.week = b.week
                    AND %s = %s AND %s = %s
                WHERE mine.batch_id = :id AND mine.status = 'FAILED' AND b.kind = 'REPORT'
                """.formatted(EmailRecipients.SESSION.formatted("d"), EmailRecipients.SESSION.formatted("b"),
                EmailRecipients.SEMESTER.formatted("d"), EmailRecipients.SEMESTER.formatted("b")), Map.of("id", batchId), Long.class));
    }

    private void requireQuota(String sender, int count) {
        // Held until the new rows are saved, so two batches cannot both take the last places.
        jdbc.queryForList("SELECT id FROM email_quota_lock FOR UPDATE", Map.of());
        int left = leftToday(sender);
        if (count > left) {
            throw new TooManyRequestsException("Today's email limit would be exceeded. " + left
                    + " more can be sent today.", (int) Duration.between(Instant.now(), startOfToday().plus(Duration.ofDays(1))).toSeconds());
        }
    }

    /** How many emails this person can still send today. */
    public int leftToday(String sender) {
        var params = new MapSqlParameterSource("today", Timestamp.from(startOfToday())).addValue("sender", sender);
        String used = """
                SELECT COUNT(*) FROM email_batch_recipients r JOIN email_batches b ON b.id = r.batch_id
                WHERE ((r.status = 'PENDING' AND (r.claim_key IS NOT NULL OR b.kind <> 'REPORT')) OR (r.status IN ('SENT', 'SENDING') AND r.sent_at >= :today))
                """;
        int all = jdbc.queryForObject(used, params, Integer.class);
        all += jdbc.queryForObject("SELECT COUNT(*) FROM password_reset_tokens WHERE created_ms >= :todayMs",
                Map.of("todayMs", startOfToday().toEpochMilli()), Integer.class);
        int own = jdbc.queryForObject(used + " AND b.created_by = :sender", params, Integer.class);
        return Math.max(0, Math.min(dailyLimit - all, dailyLimitPerSender - own));
    }

    static Instant startOfToday() {
        return LocalDate.now(INDIA).atStartOfDay(INDIA).toInstant();
    }

    /**
     * Sends one waiting recipient. Only one caller can win the claim, so a restart or a second click never sends twice.
     * Returns null when someone else already has it.
     */
    public EmailSendResult deliver(Long recipientId, Supplier<EmailSendRequest> message) {
        if (update("status = 'SENDING', sent_at = :now, error_message = NULL", recipientId, PENDING, null, null) == 0) return null;
        EmailSendResult result;
        try {
            result = emailService.sendEmail(message.get());
        } catch (RuntimeException e) {
            log.warn("email_failed recipientId={} type={}", recipientId, e.getClass().getSimpleName());
            try {
                finish(recipientId, FAILED, null, reason(e));
            } catch (DataAccessException unrecorded) {
                log.error("email_result_not_stored recipientId={} result=failed type={}", recipientId, unrecorded.getClass().getSimpleName());
            }
            throw e;
        }
        try {
            finish(recipientId, SENT, result.getMessageId(), null);
        } catch (DataAccessException e) {
            // Gmail has the message, so this must not look like a failure that can simply be repeated.
            log.error("email_result_not_stored recipientId={} result=sent type={}", recipientId, e.getClass().getSimpleName());
            throw new EmailDeliveryException("The email was sent, but this could not be recorded. Do not send it again.", null);
        }
        return result;
    }

    /** Only messages written for people are stored; anything else could contain addresses or internals. */
    static String reason(RuntimeException e) {
        boolean safe = e instanceof EmailDeliveryException || e instanceof IllegalArgumentException
                || e instanceof com.selva.authportal.exception.ResourceNotFoundException || e instanceof ConflictException;
        return safe && e.getMessage() != null ? e.getMessage() : "The email could not be prepared or sent.";
    }

    private void finish(Long recipientId, String status, String messageId, String error) {
        update("status = '" + status + "', sent_at = :now, claim_key = NULL, message_id = :message, error_message = :error",
                recipientId, SENDING, messageId, error);
        refresh(jdbc.queryForObject("SELECT batch_id FROM email_batch_recipients WHERE id = :id", Map.of("id", recipientId), Long.class));
    }

    private int update(String change, Long id, String from, String message, String error) {
        return jdbc.update("UPDATE email_batch_recipients SET " + change + " WHERE id = :id AND status = :from",
                new MapSqlParameterSource("id", id).addValue("from", from).addValue("now", Timestamp.from(Instant.now()))
                        .addValue("message", message).addValue("error", error));
    }

    /** Recounts a batch from its recipients, so the totals are always right. */
    public void refresh(Long batchId) {
        jdbc.update("""
                UPDATE email_batches b JOIN (
                    SELECT batch_id, SUM(status = 'SENT') AS sent, SUM(status = 'FAILED') AS failed,
                           SUM(status NOT IN ('SENT', 'FAILED')) AS pending
                    FROM email_batch_recipients WHERE batch_id = :id GROUP BY batch_id) c ON c.batch_id = b.id
                SET b.sent_count = c.sent, b.failed_count = c.failed, b.pending_count = c.pending,
                    b.status = CASE WHEN c.pending > 0 THEN 'PROCESSING' WHEN c.failed = 0 THEN 'COMPLETED'
                                    WHEN c.sent = 0 THEN 'FAILED' ELSE 'PARTIALLY_FAILED' END,
                    b.completed_at = IF(c.pending > 0, NULL, :now)
                """, Map.of("id", batchId, "now", Timestamp.from(Instant.now())));
    }

    /** Puts failed recipients back in the queue. */
    @Transactional
    public int requeue(EmailBatch batch, List<EmailBatchRecipient> failed) {
        requireQuota(batch.getCreatedBy(), failed.size());
        int count = 0;
        for (EmailBatchRecipient recipient : failed) {
            try {
                count += jdbc.update("""
                        UPDATE email_batch_recipients SET status = 'PENDING', retry_count = retry_count + 1, claim_key = :claim
                        WHERE id = :id AND status = 'FAILED'
                        """, new MapSqlParameterSource("id", recipient.getId()).addValue("claim", "REPORT".equals(batch.getKind())
                        ? claimKey(recipient.getStudentId(), batch, recipient.getCourseId()) : null));
            } catch (DuplicateKeyException e) {
                throw new ConflictException("One of these reports is already being sent. Check the email history before trying again.");
            }
        }
        refresh(batch.getId());
        return count;
    }

    public List<Long> waiting(Long batchId) {
        return jdbc.queryForList("SELECT id FROM email_batch_recipients WHERE batch_id = :id AND status = 'PENDING' ORDER BY id",
                Map.of("id", batchId), Long.class);
    }

    /** Report batches that still have work, for example after a restart. Records from older versions have no claim and are left alone. */
    public List<Long> unfinishedReportBatches() {
        return jdbc.queryForList("""
                SELECT DISTINCT b.id FROM email_batches b JOIN email_batch_recipients r ON r.batch_id = b.id
                WHERE b.kind = 'REPORT' AND r.status = 'PENDING' AND r.claim_key IS NOT NULL AND b.created_at < :before ORDER BY b.id
                """, Map.of("before", Timestamp.from(Instant.now().minusSeconds(60))), Long.class);
    }

    /** Work that stopped half-way is reported honestly: Gmail may already have accepted those messages. */
    public void closeInterrupted() {
        Timestamp old = Timestamp.from(Instant.now().minus(Duration.ofMinutes(15)));
        List<Long> affected = jdbc.queryForList("""
                SELECT r.id FROM email_batch_recipients r JOIN email_batches b ON b.id = r.batch_id
                WHERE (r.status = 'SENDING' AND r.sent_at < :old)
                   OR (r.status = 'PENDING' AND b.kind <> 'REPORT' AND b.created_at < :old AND COALESCE(r.sent_at, b.created_at) < :old
                       -- A long batch is still working while its other emails go out.
                       AND NOT EXISTS (SELECT 1 FROM email_batch_recipients x WHERE x.batch_id = b.id AND x.sent_at >= :old))
                """, Map.of("old", old), Long.class);
        for (Long id : affected) {
            jdbc.update("""
                    UPDATE email_batch_recipients SET claim_key = NULL,
                        error_message = IF(status = 'SENDING',
                            'Sending was interrupted, so this email may or may not have arrived. Check with the student before sending it again.',
                            'Sending was interrupted before this email was sent.'),
                        status = 'FAILED'
                    WHERE id = :id AND status IN ('SENDING', 'PENDING')
                    """, Map.of("id", id));
            refresh(jdbc.queryForObject("SELECT batch_id FROM email_batch_recipients WHERE id = :id", Map.of("id", id), Long.class));
        }
        if (!affected.isEmpty()) log.warn("email_interrupted count={}", affected.size());
    }

    public static EmailBatch.EmailBatchBuilder batch(String kind, User actor, String subject, String week) {
        return EmailBatch.builder().kind(kind).createdBy(actor == null ? "SYSTEM" : actor.getEmail())
                .subject(subject.length() > 255 ? subject.substring(0, 255) : subject).week(week);
    }
}
