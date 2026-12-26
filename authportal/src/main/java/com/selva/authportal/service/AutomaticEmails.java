package com.selva.authportal.service;

import com.selva.authportal.dto.StudentReportEmailRequest;
import com.selva.authportal.event.FeedbackSavedEvent;
import com.selva.authportal.exception.ConflictException;
import com.selva.authportal.exception.EmailDeliveryException;
import com.selva.authportal.exception.ResourceNotFoundException;
import com.selva.authportal.exception.TooManyRequestsException;
import com.selva.authportal.model.EmailAutomationConfig;
import com.selva.authportal.repository.EmailAutomationConfigRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Sends a report automatically after its feedback was finished. Every email is stored first, sent by one worker at a
 * time, repeated a few times at most when the failure is temporary, and otherwise left for an administrator.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AutomaticEmails {

    private static final List<Duration> PAUSES = List.of(Duration.ofMinutes(5), Duration.ofMinutes(30));
    private static final Duration STALE = Duration.ofMinutes(20);

    private final NamedParameterJdbcTemplate jdbc;
    private final EmailAutomationConfigRepository configs;
    private final EmailRecipients recipients;
    private final ReportEmailService reports;
    private final EmailDeliveries deliveries;
    private final AuditService audit;
    private final ThreadPoolTaskExecutor emailBatchExecutor;

    record Entry(long id, String studentId, String week, int semester, int sessionYear, Long courseId, int attempts, long createdMs) {}

    /** Thrown when an entry must not be sent although nothing failed. */
    private static class NotNeeded extends RuntimeException {
        NotNeeded(String reason) { super(reason); }
    }

    /** Part of the transaction that saves the feedback. A problem here must never undo the feedback. */
    @EventListener
    public void store(FeedbackSavedEvent event) {
        try {
            if (config() == null) return;
            jdbc.update("""
                    INSERT INTO email_automation_queue(student_id, week, semester, session_year, course_id, created_ms, updated_ms, next_ms)
                    VALUES (:student, :week, :semester, :session, :course, :now, :now, :now)
                    """, identity(event).addValue("now", now()));
        } catch (DuplicateKeyException e) {
            log.debug("automatic_email result=already_waiting");
        } catch (PessimisticLockingFailureException e) {
            throw e; // the database has already undone the feedback too, so the teacher must be told to save again
        } catch (DataAccessException e) {
            log.error("automatic_email result=not_stored type={}", e.getClass().getSimpleName());
        }
    }

    /** After the feedback is safe, on another thread. Without a free thread the timer sends the email later. */
    @TransactionalEventListener
    public void start(FeedbackSavedEvent event) {
        try {
            emailBatchExecutor.execute(this::sendDue);
        } catch (TaskRejectedException e) {
            log.warn("automatic_email result=delayed reason=busy");
            jdbc.update("UPDATE email_automation_queue SET message = 'The server was busy, so this email is sent a little later.' WHERE state = 'WAITING' AND "
                    + "student_id = :student AND week = :week AND semester = :semester AND session_year = :session AND course_id <=> :course", identity(event));
        }
    }

    private static MapSqlParameterSource identity(FeedbackSavedEvent event) {
        return new MapSqlParameterSource("student", event.studentId()).addValue("week", event.week()).addValue("semester", event.semester())
                .addValue("session", event.sessionYear()).addValue("course", event.courseId());
    }

    @Scheduled(initialDelayString = "${app.mail.resume-ms:60000}", fixedDelayString = "${app.mail.resume-ms:60000}")
    public void resume() {
        recover();
        sendDue();
    }

    void sendDue() {
        List<Entry> due = jdbc.query("""
                SELECT id, student_id, week, semester, session_year, course_id, attempts, created_ms FROM email_automation_queue
                WHERE state = 'WAITING' AND next_ms <= :now ORDER BY next_ms, id LIMIT 50
                """, Map.of("now", now()), (row, i) -> new Entry(row.getLong(1), row.getString(2), row.getString(3), row.getInt(4), row.getInt(5),
                row.getObject(6) == null ? null : row.getLong(6), row.getInt(7) + 1, row.getLong(8)));
        for (Entry entry : due) {
            // Only one worker wins an entry.
            if (jdbc.update("UPDATE email_automation_queue SET state = 'RUNNING', attempts = attempts + 1, updated_ms = :now WHERE id = :id AND state = 'WAITING'",
                    Map.of("id", entry.id(), "now", now())) == 0) continue;
            send(entry);
        }
    }

    private void send(Entry entry) {
        try {
            EmailAutomationConfig config = check(entry);
            reports.sendStudentReportEmail(StudentReportEmailRequest.builder().studentId(entry.studentId()).week(entry.week())
                    .semester(entry.semester()).sessionYear(entry.sessionYear()).courseId(entry.courseId())
                    .provider("all".equalsIgnoreCase(config.getProvider()) ? null : config.getProvider()).reportFormat(config.getReportFormat())
                    .customMessage("Automated notification: Your evaluation report has been finalized by faculty.").build(), null);
            finish(entry, "DONE", null);
        } catch (NotNeeded e) {
            finish(entry, "SKIPPED", e.getMessage());
        } catch (RuntimeException e) {
            log.warn("automatic_email result=failed queue_id={} attempt={} type={}", entry.id(), entry.attempts(), e.getClass().getSimpleName());
            Duration pause = pause(e, entry.attempts());
            if (pause != null) {
                jdbc.update("UPDATE email_automation_queue SET state = 'WAITING', message = :message, updated_ms = :now, next_ms = :next, attempts = attempts - :free WHERE id = :id AND state = 'RUNNING'",
                        Map.of("free", e instanceof TooManyRequestsException ? 1 : 0, // waiting for the next day is no attempt
                                "id", entry.id(), "message", reason(e), "now", now(), "next", now() + pause.toMillis()));
                return;
            }
            finish(entry, "FAILED", reason(e));
            // A refused email has no line in the email history, so the reason is kept here as well.
            audit.failed("AUTOMATIC_EMAIL_FAILED", "STUDENT", entry.studentId(), entry.week() + ": " + reason(e));
        }
    }

    /** The settings and the report are read again, because both may have changed while the entry waited. */
    private EmailAutomationConfig check(Entry entry) {
        EmailAutomationConfig config = config();
        if (config == null) throw new NotNeeded("Automatic emails are switched off.");
        if (differs(config.getSessionYear(), entry.sessionYear()) || differs(config.getSemester(), entry.semester())
                || differs(config.getCourseId(), entry.courseId()) || (EmailBatchService.any(config.getWeek()) != null
                && EvaluationService.normalizeWeek(config.getWeek()).weekNumber() != EvaluationService.normalizeWeek(entry.week()).weekNumber())) {
            throw new NotNeeded("The settings for automatic emails do not include this report.");
        }
        var found = recipients.candidates(EmailBatchService.filter(entry.week(), entry.sessionYear(), entry.semester(), entry.courseId(),
                config.getBranch(), config.getAcademicYear(), config.getSection(), entry.studentId()), null);
        if (found.isEmpty()) throw new NotNeeded("The settings for automatic emails do not include this student.");
        if (!stillReviewed(entry)) throw new NotNeeded("The review was withdrawn before the email was sent.");
        List<String> earlier = earlierEmails(entry, found.getFirst().person().email());
        // On a first attempt, or when an administrator repeats it, a person has decided. Later attempts must not guess.
        if (entry.attempts() > 1 && !earlier.isEmpty() && earlier.getFirst().equals("UNCLEAR")) {
            throw new IllegalArgumentException("An earlier email for this report was interrupted and may have arrived. Look at the email history before repeating it.");
        }
        if (!earlier.contains("SENT") && (earlier.contains("SENDING") || earlier.contains("PENDING"))) {
            throw new ConflictException("This report is being sent in another way at this moment.");
        }
        if (found.stream().anyMatch(c -> c.hasReport() && !c.conflict() && !c.sent() && c.person().email() != null)) return config;
        if (found.stream().anyMatch(EmailRecipients.Candidate::sent)) throw new NotNeeded("This report was already sent.");
        if (found.stream().anyMatch(EmailRecipients.Candidate::conflict)) {
            throw new IllegalArgumentException("This week has marks in an evaluation report and in a lab submission. Compare them on the marks page first.");
        }
        if (found.stream().noneMatch(EmailRecipients.Candidate::hasReport)) throw new ResourceNotFoundException("The report no longer exists.");
        throw new IllegalArgumentException("The student has no official email address.");
    }

    private boolean stillReviewed(Entry entry) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM teacher_feedbacks f WHERE f.student_id = :student AND f.week = :week AND f.reviewed AND f.course_id <=> :course AND "
                + EmailRecipients.SESSION.formatted("f") + " = :session AND " + EmailRecipients.SEMESTER.formatted("f") + " = :semester", values(entry), Integer.class) > 0;
    }

    /** The states of this report's emails to the student, newest first. */
    private List<String> earlierEmails(Entry entry, String email) {
        return jdbc.queryForList("""
                SELECT IF(r.status = 'FAILED' AND r.error_message LIKE 'Sending was interrupted, so%', 'UNCLEAR', r.status)
                FROM email_batch_recipients r JOIN email_batches b ON b.id = r.batch_id
                WHERE b.kind = 'REPORT' AND b.week = :week AND b.session_year = :session AND b.semester = :semester AND r.student_id = :student
                  AND r.email = :email AND (r.course_id <=> :course OR r.course_id IS NULL OR :course IS NULL)
                  AND (r.status <> 'PENDING' OR r.claim_key IS NOT NULL) ORDER BY r.id DESC
                """, values(entry).addValue("email", email), String.class);
    }

    private static MapSqlParameterSource values(Entry entry) {
        return identity(new FeedbackSavedEvent(entry.studentId(), entry.week(), entry.semester(), entry.sessionYear(), entry.courseId()));
    }

    /** How long to wait before the next attempt, or null when a person has to look at it. */
    private static Duration pause(RuntimeException e, int attempts) {
        if (e instanceof TooManyRequestsException limit) return Duration.ofSeconds(Math.max(60, limit.getRetryAfterSeconds()));
        if (attempts > PAUSES.size()) return null;
        if (e instanceof ConflictException) return STALE; // it is being sent in another way at this moment
        boolean temporary = e instanceof EmailDeliveryException delivery ? delivery.isTemporary() : e instanceof DataAccessException;
        return temporary ? PAUSES.get(attempts - 1) : null;
    }

    private static String reason(RuntimeException e) {
        return e instanceof TooManyRequestsException ? "Today's email limit is reached." : EmailDeliveries.reason(e);
    }

    private void finish(Entry entry, String state, String message) {
        jdbc.update("UPDATE email_automation_queue SET state = :state, active = NULL, message = :message, updated_ms = :now WHERE id = :id AND state = 'RUNNING'",
                new MapSqlParameterSource("id", entry.id()).addValue("state", state).addValue("message", message).addValue("now", now()));
    }

    /** After a restart in the middle of an entry: what surely was not sent waits again, anything unclear is left to a person. */
    void recover() {
        Map<Long, Long> stale = new java.util.LinkedHashMap<>();
        jdbc.query("SELECT id, created_ms FROM email_automation_queue WHERE state = 'RUNNING' AND updated_ms < :old",
                Map.of("old", now() - STALE.toMillis()), row -> { stale.put(row.getLong(1), row.getLong(2)); });
        if (stale.isEmpty()) return;
        deliveries.closeInterrupted();
        for (Long id : stale.keySet()) {
            String email = jdbc.queryForList("""
                    SELECT r.status FROM email_automation_queue q JOIN email_batches b ON b.kind = 'REPORT' AND b.week = q.week
                        AND b.session_year = q.session_year AND b.semester = q.semester AND b.created_at >= :since
                    JOIN email_batch_recipients r ON r.batch_id = b.id AND r.student_id = q.student_id AND r.course_id <=> q.course_id
                    WHERE q.id = :id ORDER BY r.status = 'SENT' DESC, r.id DESC LIMIT 1
                    """, Map.of("id", id, "since", new java.sql.Timestamp(stale.get(id) - 1000)), String.class).stream().findFirst().orElse("");
            boolean sent = "SENT".equals(email), never = email.isEmpty();
            jdbc.update("""
                    UPDATE email_automation_queue SET state = :state, active = :active, message = :message, updated_ms = :now, next_ms = :now
                    WHERE id = :id AND state = 'RUNNING'
                    """, new MapSqlParameterSource("id", id).addValue("now", now()).addValue("active", never ? 1 : null)
                    .addValue("state", sent ? "DONE" : never ? "WAITING" : "FAILED")
                    .addValue("message", sent ? null : never ? "Sending was interrupted before it began."
                            : "Sending was interrupted. The email may have arrived; look at the email history before repeating it."));
        }
        log.warn("automatic_email result=recovered count={}", stale.size());
    }

    /** What still waits or failed, newest first. */
    public Map<String, Object> open(int page, int size) {
        if (page < 0 || size < 1 || size > 100) throw new IllegalArgumentException("Invalid page or page size.");
        return Map.of("items", jdbc.queryForList("""
                        SELECT q.id, q.student_id AS studentId, q.week, q.semester, q.session_year AS sessionYear, c.lab_name AS subject, q.state,
                               q.attempts, q.message, q.created_ms AS createdAt, q.updated_ms AS updatedAt, q.next_ms AS nextAt
                        FROM email_automation_queue q LEFT JOIN academic_lab_courses c ON c.id = q.course_id
                        WHERE q.state IN ('WAITING', 'RUNNING', 'FAILED') ORDER BY q.state = 'FAILED' DESC, q.updated_ms DESC, q.id DESC LIMIT :size OFFSET :offset
                        """, Map.of("size", size, "offset", (long) page * size)),
                "totalItems", jdbc.queryForObject("SELECT COUNT(*) FROM email_automation_queue WHERE state IN ('WAITING', 'RUNNING', 'FAILED')", Map.of(), Long.class));
    }

    /** An administrator lets a failed email be tried again. */
    public void retry(long id) {
        int changed;
        try {
            changed = jdbc.update("UPDATE email_automation_queue SET state = 'WAITING', active = 1, attempts = 0, updated_ms = :now, next_ms = :now WHERE id = :id AND state = 'FAILED'",
                    Map.of("id", id, "now", now()));
        } catch (DuplicateKeyException e) {
            throw new ConflictException("A newer email for this report is already waiting.");
        }
        if (changed == 0) throw new ConflictException("Only a failed email can be repeated. Load the list again.");
        audit.done("AUTOMATIC_EMAIL_RETRIED", "EMAIL_AUTOMATION", id, null);
        try {
            emailBatchExecutor.execute(this::sendDue);
        } catch (TaskRejectedException e) {
            log.warn("automatic_email result=delayed reason=busy");
        }
    }

    /** The settings, or null when automatic emails are off. */
    private EmailAutomationConfig config() {
        EmailAutomationConfig config = configs.findFirstByOrderByIdAsc().orElse(null);
        return config != null && Boolean.TRUE.equals(config.getEnabled()) && "ON_FEEDBACK_SAVED".equalsIgnoreCase(config.getTriggerType()) ? config : null;
    }

    private static boolean differs(Object wanted, Object actual) {
        return wanted != null && !wanted.equals(actual);
    }

    private static long now() {
        return System.currentTimeMillis();
    }
}
