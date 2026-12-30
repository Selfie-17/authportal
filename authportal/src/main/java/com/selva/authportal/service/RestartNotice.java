package com.selva.authportal.service;

import com.selva.authportal.email.EmailService;
import com.selva.authportal.exception.EmailDeliveryException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Properties;

/**
 * Tells every active administrator by email that the portal started again. Off unless app.mail.restart-notice=true.
 * At most one email per pause: a start inside the pause is reported when the pause is over, so a portal that
 * crashes again and again cannot fill the mailboxes. A portal that never becomes ready cannot send anything.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.mail.restart-notice", havingValue = "true")
public class RestartNotice {
    static final Duration PAUSE = Duration.ofMinutes(10);
    private static final int ATTEMPTS = 10;
    private static final Path BOOT_ID = Path.of("/proc/sys/kernel/random/boot_id");
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("d MMMM yyyy, HH:mm:ss", Locale.ENGLISH).withZone(ZoneId.of("Asia/Kolkata"));

    /** Waiting is replaced in tests. */
    interface Sleeper { void sleep(Duration time) throws InterruptedException; }

    private final EmailService email;
    private final JdbcTemplate jdbc;
    private final Path file;
    private final Path bootId;
    private final Sleeper sleeper;
    private volatile Thread sender;
    private volatile boolean closing;

    @Autowired
    public RestartNotice(EmailService email, JdbcTemplate jdbc,
                         @Value("${app.mail.restart-notice-file:logs/restart-notice.properties}") String file) {
        this(email, jdbc, Path.of(file), BOOT_ID, Thread::sleep);
    }

    RestartNotice(EmailService email, JdbcTemplate jdbc, Path file, Path bootId, Sleeper sleeper) {
        this.email = email;
        this.jdbc = jdbc;
        this.file = file;
        this.bootId = bootId;
        this.sleeper = sleeper;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void started() {
        Instant now = Instant.now();
        sender = Thread.ofVirtual().name("restart-notice").start(() -> {
            try {
                report(now);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException e) {
                log.error("restart_notice result=error type={}", e.getClass().getSimpleName());
            }
        });
    }

    /** A normal stop leaves a mark. Without it, the next start says that the portal ended unexpectedly. */
    @EventListener(ContextClosedEvent.class)
    public void stopping() {
        Thread running = sender;
        if (running == null) return;
        running.interrupt();
        closing = true;
        write(read());
    }

    void report(Instant start) throws InterruptedException {
        Properties state = read();
        boolean known = state.containsKey("starts");
        String boot = bootId();
        String line = TIME.format(start) + ": " + (!known ? "first start with this message"
                : !boot.equals(state.getProperty("boot")) ? "the computer had restarted"
                : "normally".equals(state.getProperty("stopped")) ? "after a normal stop"
                : "after an unexpected end (a crash or a forced stop)");
        int starts = number(state, "starts") + 1;
        String lines = starts > 20 ? state.getProperty("lines") : state.getProperty("lines", "") + line + "\n";
        state.remove("stopped");
        state.setProperty("boot", boot);
        state.setProperty("starts", String.valueOf(starts));
        state.setProperty("lines", lines);
        write(state);

        Duration wait = Duration.between(Instant.now(), Instant.ofEpochMilli(time(state)).plus(PAUSE));
        // A clock that was set back must not hold the message for longer than one pause.
        if (wait.isPositive()) sleeper.sleep(wait.compareTo(PAUSE) > 0 ? PAUSE : wait);

        if (send(starts, lines)) {
            state.setProperty("starts", "0");
            state.setProperty("lines", "");
            state.setProperty("sent", String.valueOf(System.currentTimeMillis()));
            write(state);
        }
    }

    /** After a restart of the computer the network can be missing for a while, so a message that surely did not leave is tried again. */
    private boolean send(int starts, String lines) throws InterruptedException {
        List<String> open = new ArrayList<>(jdbc.queryForList(
                "SELECT email FROM users WHERE role='ADMIN' AND enabled=TRUE ORDER BY id", String.class));
        int all = open.size(), sent = 0;
        String subject = starts == 1 ? "RGUKT Lab Portal: the portal was restarted"
                : "RGUKT Lab Portal: the portal was restarted " + starts + " times";
        String text = "The RGUKT Lab Portal started again and is ready.\n\n" + lines
                + (starts > 20 ? "... and " + (starts - 20) + " more\n" : "")
                + "\nVersion: " + Objects.requireNonNullElse(getClass().getPackage().getImplementationVersion(), "development")
                + "\n\nYou get this email because you are an administrator of the portal. "
                + "There is at most one such email in " + PAUSE.toMinutes() + " minutes.";
        for (int attempt = 1; attempt <= ATTEMPTS && !open.isEmpty(); attempt++) {
            if (attempt > 1) sleeper.sleep(Duration.ofMinutes(1));
            for (String address : List.copyOf(open)) {
                try {
                    if (email.sendEmail(address, subject, text).isSuccess()) sent++;
                    open.remove(address);
                } catch (EmailDeliveryException e) {
                    if (!e.isTemporary()) open.remove(address);
                } catch (IllegalStateException e) {
                    log.error("restart_notice result=email_not_configured");
                    return false;
                }
            }
        }
        log.info("restart_notice starts={} administrators={} sent={}", starts, all, sent);
        return sent > 0;
    }

    private Properties read() {
        Properties state = new Properties();
        if (Files.exists(file)) try (var in = Files.newBufferedReader(file)) {
            state.load(in);
        } catch (IOException | IllegalArgumentException e) {
            log.warn("restart_notice state=unreadable type={}", e.getClass().getSimpleName());
        }
        return state;
    }

    private synchronized void write(Properties state) {
        if (closing) state.setProperty("stopped", "normally");
        try {
            if (file.toAbsolutePath().getParent() != null) Files.createDirectories(file.toAbsolutePath().getParent());
            try (var out = Files.newBufferedWriter(file)) { state.store(out, "Restart emails to the administrators"); }
        } catch (IOException e) {
            log.warn("restart_notice state=not_saved type={}", e.getClass().getSimpleName());
        }
    }

    private String bootId() {
        try { return Files.readString(bootId).trim(); } catch (IOException e) { return "unknown"; }
    }

    private static int number(Properties state, String key) { return (int) parse(state, key); }
    private static long time(Properties state) { return parse(state, "sent"); }
    private static long parse(Properties state, String key) {
        try { return Long.parseLong(state.getProperty(key, "0")); } catch (NumberFormatException e) { return 0; }
    }
}
