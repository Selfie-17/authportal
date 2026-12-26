package com.selva.authportal.service;

import com.selva.authportal.dto.AuthResponse;
import com.selva.authportal.dto.UserResponse;
import com.selva.authportal.email.EmailService;
import com.selva.authportal.exception.EmailDeliveryException;
import com.selva.authportal.exception.InvalidCredentialsException;
import com.selva.authportal.exception.TooManyRequestsException;
import com.selva.authportal.model.User;
import com.selva.authportal.security.JwtService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;

@Service
public class AcademicEmailVerificationService {
    private static final long COOLDOWN = Duration.ofMinutes(1).toMillis();
    private static final long TTL = Duration.ofMinutes(10).toMillis();
    private static final long SEND_WINDOW = Duration.ofHours(1).toMillis();
    private static final int MAX_SENDS = 4;
    private static final int ATTEMPTS = 5;

    private final NamedParameterJdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final EmailService email;
    private final JwtService jwt;
    private final StudentRosterService roster;
    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public AcademicEmailVerificationService(NamedParameterJdbcTemplate jdbc, TransactionTemplate transactions,
            EmailService email, JwtService jwt, StudentRosterService roster, @Value("${app.jwt.secret}") String secret) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.email = email;
        this.jwt = jwt;
        this.roster = roster;
        this.key = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
    }

    public void send(User student, String sessionToken) {
        if (!email.isConfigured()) {
            throw new EmailDeliveryException("Email verification is unavailable. Sign in using institutional Google instead.", null);
        }
        String code = String.format(Locale.ROOT, "%08d", random.nextInt(100_000_000));
        byte[] digest = digest(sessionToken, code);
        Boolean reserved = transactions.execute(status -> {
            var account = Map.of("id", student.getId(), "email", student.getEmail());
            if (jdbc.queryForList("""
                    SELECT u.id FROM users u JOIN student_roster r
                      ON u.email=CONVERT(r.email USING utf8mb4) COLLATE utf8mb4_unicode_ci
                    WHERE u.id=:id AND u.email=:email AND u.role='STUDENT' AND u.enabled=TRUE FOR UPDATE
                    """, account).isEmpty()) return false;
            long now = System.currentTimeMillis();
            var previous = jdbc.queryForList("""
                    SELECT sent_ms,first_sent_ms,sent_count FROM academic_email_challenges WHERE user_id=:id
                    """, account).stream().findFirst().orElse(Map.of());
            boolean sameWindow = !previous.isEmpty() && now - ((Number) previous.get("first_sent_ms")).longValue() < SEND_WINDOW;
            int count = sameWindow ? ((Number) previous.get("sent_count")).intValue() : 0;
            long wait = count >= MAX_SENDS ? ((Number) previous.get("first_sent_ms")).longValue() + SEND_WINDOW - now
                    : previous.isEmpty() ? 0 : ((Number) previous.get("sent_ms")).longValue() + COOLDOWN - now;
            if (wait > 0) {
                throw new TooManyRequestsException("Please wait before requesting another verification code.", wait / 1000 + 1);
            }
            long firstSent = sameWindow ? ((Number) previous.get("first_sent_ms")).longValue() : now;
            jdbc.update("""
                    INSERT INTO academic_email_challenges(user_id,challenge_hash,expires_ms,sent_ms,first_sent_ms,sent_count,attempts_left)
                    VALUES (:id,:hash,:expires,:now,:firstSent,:count,:attempts)
                    ON DUPLICATE KEY UPDATE challenge_hash=:hash,expires_ms=:expires,sent_ms=:now,first_sent_ms=:firstSent,
                      sent_count=:count,attempts_left=:attempts
                    """, Map.of("id", student.getId(), "hash", digest, "expires", now + TTL, "now", now,
                            "firstSent", firstSent, "count", count + 1, "attempts", ATTEMPTS));
            return true;
        });
        if (!Boolean.TRUE.equals(reserved)) return;
        try {
            if (email.sendEmail(student.getEmail(), "AuthPortal verification code",
                    "Your AuthPortal code is " + code + ". It expires in 10 minutes.").isSuccess()) return;
        } catch (RuntimeException ignored) {
            // Do not expose mail transport or credential details in an authentication response.
        }
        jdbc.update("UPDATE academic_email_challenges SET attempts_left=0 WHERE user_id=:id AND challenge_hash=:hash",
                Map.of("id", student.getId(), "hash", digest));
        throw new EmailDeliveryException("Email delivery failed. Try again later or sign in using institutional Google.", null);
    }

    public AuthResponse verify(User student, String sessionToken, String code) {
        if (code == null || !code.matches("[0-9]{8}")) throw new IllegalArgumentException("Enter the eight-digit code.");
        byte[] digest = digest(sessionToken, code);
        Boolean verified = transactions.execute(status -> {
            var params = Map.of("id", student.getId());
            var challenge = jdbc.queryForList("""
                    SELECT challenge_hash,expires_ms,attempts_left FROM academic_email_challenges WHERE user_id=:id FOR UPDATE
                    """, params).stream().findFirst().orElse(Map.of());
            if (challenge.isEmpty() || ((Number) challenge.get("expires_ms")).longValue() < System.currentTimeMillis()) return false;
            int attempts = ((Number) challenge.get("attempts_left")).intValue();
            if (attempts <= 0) return false;
            boolean matches = MessageDigest.isEqual((byte[]) challenge.get("challenge_hash"), digest);
            jdbc.update("UPDATE academic_email_challenges SET attempts_left=:attempts WHERE user_id=:id",
                    Map.of("id", student.getId(), "attempts", matches ? 0 : attempts - 1));
            if (matches) {
                // The person signed in with this password also reads the mailbox, so the password is theirs.
                jdbc.update("""
                        UPDATE users SET password_confirmed=TRUE
                        WHERE id=:id AND password IS NOT NULL AND password_held=FALSE
                        """, params);
            }
            return matches;
        });
        if (!Boolean.TRUE.equals(verified)) throw new InvalidCredentialsException("The verification code is invalid or expired.");
        return AuthResponse.builder()
                .token(jwt.generateToken(student, true)).tokenType("Bearer").expiresIn(jwt.getExpirationMs() / 1000)
                .user(roster.applyVerifiedStudentProfile(UserResponse.fromEntity(student))).build();
    }

    private byte[] digest(String token, String code) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return mac.doFinal(("academic-email:" + token + ":" + code).getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("The email verification code could not be signed.", e);
        }
    }
}
