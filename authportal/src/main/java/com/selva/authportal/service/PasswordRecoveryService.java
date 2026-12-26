package com.selva.authportal.service;

import com.selva.authportal.email.EmailService;
import com.selva.authportal.exception.InvalidSubmissionException;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.UserRepository;
import com.selva.authportal.security.LoginRateLimiter;
import com.selva.authportal.security.UserCacheService;
import com.selva.authportal.security.oauth2.OAuth2FrontendUrlResolver;
import com.selva.authportal.util.LogSafe;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Lets the owner of an email address choose a new password through a short-lived, single-use link. */
@Slf4j
@Service
public class PasswordRecoveryService {

    private static final long TTL_MS = Duration.ofMinutes(30).toMillis();
    private static final long COOLDOWN_MS = Duration.ofMinutes(1).toMillis();
    private static final long WINDOW_MS = Duration.ofHours(1).toMillis();
    private static final int MAX_PER_WINDOW = 4;

    private final NamedParameterJdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final UserRepository users;
    private final EmailService email;
    private final PasswordEncoder passwords;
    private final UserCacheService userCache;
    private final LoginRateLimiter loginLimiter;
    private final AuditService audit;
    private final String frontendUrl;
    private final SecureRandom random = new SecureRandom();

    /** Keeps strangers from using up the mailbox's daily allowance by asking for many accounts. */
    @Value("${app.mail.recovery-daily-limit:100}")
    private int dailyLimit = 100;

    public PasswordRecoveryService(NamedParameterJdbcTemplate jdbc, TransactionTemplate transactions,
                                   UserRepository users, EmailService email, PasswordEncoder passwords,
                                   UserCacheService userCache, LoginRateLimiter loginLimiter, AuditService audit,
                                   @Value("${app.cors.allowed-origins:http://localhost:5173}") String origins) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.users = users;
        this.email = email;
        this.passwords = passwords;
        this.userCache = userCache;
        this.loginLimiter = loginLimiter;
        this.audit = audit;
        List<String> parsed = OAuth2FrontendUrlResolver.parseOrigins(origins);
        this.frontendUrl = parsed.isEmpty() ? "http://localhost:5173" : parsed.getFirst().replaceAll("/+$", "");
    }

    /**
     * Runs in the background, so the caller gets the same answer in the same time whether or not
     * the address has an account.
     */
    @Async("recoveryExecutor")
    public void request(String rawEmail) {
        String address = rawEmail.trim().toLowerCase(Locale.ROOT);
        try {
            if (!email.isConfigured()) {
                log.error("password_recovery result=email_not_configured");
                return;
            }
            String token = newToken();
            User user = transactions.execute(status -> reserve(address, token));
            if (user == null) {
                log.info("password_recovery result=not_sent");
                return;
            }
            // The token is in the fragment, which browsers never send to a server or a proxy log.
            boolean sent = false;
            try {
                sent = email.sendEmail(user.getEmail(), "Reset your RGUKT Lab Portal password",
                        "Use this link within 30 minutes to choose a new password:\n\n"
                                + frontendUrl + "/reset-password#token=" + token
                                + "\n\nIf you did not ask for this, ignore this email. Your password has not changed.").isSuccess();
            } finally {
                // A link that never arrived must not count against the person's next attempt.
                if (!sent) jdbc.update("DELETE FROM password_reset_tokens WHERE token_hash=:hash", Map.of("hash", hash(token)));
            }
            log.info("password_recovery user_id={} result={}", user.getId(), sent ? "sent" : "delivery_failed");
        } catch (RuntimeException ex) {
            log.error("password_recovery account={} result=error type={}", LogSafe.email(address), ex.getClass().getSimpleName());
        }
    }

    private User reserve(String address, String token) {
        var found = jdbc.queryForList("""
                SELECT id FROM users WHERE email=:email AND enabled=TRUE AND password IS NOT NULL FOR UPDATE
                """, Map.of("email", address), Long.class);
        if (found.isEmpty()) return null;
        long userId = found.getFirst();
        long now = System.currentTimeMillis();
        var recent = jdbc.queryForMap("""
                SELECT COUNT(*) AS sent, COALESCE(MAX(created_ms), 0) AS latest FROM password_reset_tokens
                WHERE user_id=:user AND created_ms>:since
                """, Map.of("user", userId, "since", now - WINDOW_MS));
        if (((Number) recent.get("sent")).intValue() >= MAX_PER_WINDOW
                || now - ((Number) recent.get("latest")).longValue() < COOLDOWN_MS) return null;
        if (jdbc.queryForObject("SELECT COUNT(*) FROM password_reset_tokens WHERE created_ms>=:today",
                Map.of("today", EmailDeliveries.startOfToday().toEpochMilli()), Integer.class) >= dailyLimit) {
            log.warn("password_recovery result=daily_limit_reached");
            return null;
        }
        // Today's rows stay, because they are counted above and in the daily email limit.
        jdbc.update("DELETE FROM password_reset_tokens WHERE user_id=:user AND created_ms<=:since",
                Map.of("user", userId, "since", Math.min(now - WINDOW_MS, EmailDeliveries.startOfToday().toEpochMilli() - 1)));
        jdbc.update("""
                INSERT INTO password_reset_tokens(user_id, token_hash, created_ms, expires_ms)
                VALUES (:user, :hash, :now, :expires)
                """, Map.of("user", userId, "hash", hash(token), "now", now, "expires", now + TTL_MS));
        return users.findById(userId).orElse(null);
    }

    public void reset(String token, String newPassword) {
        PasswordRules.check(newPassword);
        String encoded = passwords.encode(newPassword);
        String address = transactions.execute(status -> {
            long now = System.currentTimeMillis();
            byte[] hash = hash(token == null ? "" : token.trim());
            if (jdbc.update("""
                    UPDATE password_reset_tokens SET used_ms=:now
                    WHERE token_hash=:hash AND used_ms IS NULL AND expires_ms>:now
                    """, Map.of("now", now, "hash", hash)) != 1) return null;
            Long userId = jdbc.queryForObject("SELECT user_id FROM password_reset_tokens WHERE token_hash=:hash",
                    Map.of("hash", hash), Long.class);
            User user = users.findById(userId).filter(User::isEnabled).orElse(null);
            if (user == null) return null;
            // Any other link that was already sent stops working too.
            jdbc.update("UPDATE password_reset_tokens SET used_ms=:now WHERE user_id=:user AND used_ms IS NULL",
                    Map.of("now", now, "user", userId));
            user.setPassword(encoded);
            user.setPasswordConfirmed(true);
            user.setPasswordHeld(false);
            users.saveAndFlush(user);
            users.endSessions(userId);
            audit.done("PASSWORD_RESET", "USER", userId, null);
            return user.getEmail();
        });
        if (address == null) {
            throw new InvalidSubmissionException("This reset link is invalid or has expired. Request a new one.");
        }
        userCache.evict(address);
        loginLimiter.forget(address);
    }

    private String newToken() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static byte[] hash(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
