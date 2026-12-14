package com.selva.authportal.service;

import com.selva.authportal.dto.UserResponse;
import com.selva.authportal.email.EmailSendResult;
import com.selva.authportal.email.EmailService;
import com.selva.authportal.exception.InvalidCredentialsException;
import com.selva.authportal.model.AuthProvider;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import com.selva.authportal.security.JwtService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AcademicEmailVerificationServiceTest {
    @Test
    void consumesOneSuccessfulSessionBoundCodeAndCountsAnIncorrectAttempt() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var transactions = mock(TransactionTemplate.class);
        var email = mock(EmailService.class);
        var roster = mock(StudentRosterService.class);
        String secret = "test-academic-code-key-at-least-32-characters";
        var jwt = new JwtService(secret, 60_000);
        var service = new AcademicEmailVerificationService(jdbc, transactions, email, jwt, roster, secret);
        var student = User.builder().id(1L).email("n240001@rguktn.ac.in").role(Role.STUDENT)
                .authProvider(AuthProvider.LOCAL).build();
        String token = jwt.generateToken(student);
        var digest = new AtomicReference<byte[]>();
        var code = new AtomicReference<String>();
        var attempts = new AtomicInteger();
        when(transactions.execute(any())).thenAnswer(call -> call.<TransactionCallback<?>>getArgument(0).doInTransaction(null));
        when(jdbc.queryForList(contains("SELECT u.id FROM users"), anyMap())).thenReturn(List.of(Map.of("id", 1L)));
        when(jdbc.queryForList(contains("SELECT sent_ms"), anyMap())).thenReturn(List.of());
        when(jdbc.update(contains("INSERT INTO academic_email_challenges"), anyMap())).thenAnswer(call -> {
            Map<String, Object> values = call.getArgument(1);
            digest.set((byte[]) values.get("hash"));
            attempts.set((int) values.get("attempts"));
            return 1;
        });
        when(jdbc.queryForList(contains("SELECT challenge_hash"), anyMap())).thenAnswer(call ->
                List.of(Map.of("challenge_hash", digest.get(), "expires_ms", Long.MAX_VALUE, "attempts_left", attempts.get())));
        when(jdbc.update(contains("SET attempts_left=:attempts"), anyMap())).thenAnswer(call -> {
            Map<String, Object> values = call.getArgument(1);
            attempts.set((int) values.get("attempts"));
            return 1;
        });
        when(email.isConfigured()).thenReturn(true);
        when(email.sendEmail(eq(student.getEmail()), anyString(), anyString())).thenAnswer(call -> {
            String body = call.getArgument(2);
            code.set(body.replaceAll("[^0-9]", "").substring(0, 8));
            return EmailSendResult.builder().success(true).build();
        });
        when(roster.applyVerifiedStudentProfile(any(UserResponse.class))).thenAnswer(call -> call.getArgument(0));

        service.send(student, token);
        assertThatThrownBy(() -> service.verify(student, token + "different", code.get())).isInstanceOf(InvalidCredentialsException.class);
        assertThat(attempts.get()).isEqualTo(4);
        var verified = service.verify(student, token, code.get());
        assertThat(jwt.extractAllClaims(verified.getToken()).get("verifiedEmail")).isEqualTo(true);
        assertThatThrownBy(() -> service.verify(student, token, code.get())).isInstanceOf(InvalidCredentialsException.class);
    }
}
