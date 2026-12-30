package com.selva.authportal.service;

import com.selva.authportal.email.EmailSendResult;
import com.selva.authportal.email.EmailService;
import com.selva.authportal.exception.EmailDeliveryException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RestartNoticeTest {
    @TempDir Path folder;
    private final EmailService email = mock(EmailService.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final List<Duration> waits = new ArrayList<>();
    private Path boot;

    @BeforeEach
    void setUp() throws Exception {
        boot = Files.writeString(folder.resolve("boot"), "one");
        when(jdbc.queryForList(contains("role='ADMIN' AND enabled=TRUE"), eq(String.class)))
                .thenReturn(List.of("first@example.org", "second@example.org"));
        when(email.sendEmail(anyString(), anyString(), anyString())).thenReturn(EmailSendResult.builder().success(true).build());
    }

    private RestartNotice notice() {
        return new RestartNotice(email, jdbc, folder.resolve("logs/state.properties"), boot, waits::add);
    }

    private String lastText() {
        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(email, org.mockito.Mockito.atLeastOnce()).sendEmail(eq("second@example.org"), anyString(), text.capture());
        return text.getValue();
    }

    @Test
    void everyActiveAdministratorGetsOneEmail() throws Exception {
        notice().report(Instant.now());

        verify(email).sendEmail(eq("first@example.org"), eq("RGUKT Lab Portal: the portal was restarted"), anyString());
        verify(email).sendEmail(eq("second@example.org"), anyString(), contains("first start with this message"));
        assertThat(waits).isEmpty();
    }

    @Test
    void aSecondStartInsideThePauseWaitsAndSaysThatTheEndWasUnexpected() throws Exception {
        notice().report(Instant.now());
        notice().report(Instant.now());

        assertThat(waits).hasSize(1);
        assertThat(waits.getFirst()).isBetween(Duration.ofMinutes(9), RestartNotice.PAUSE);
        assertThat(lastText()).contains("after an unexpected end").doesNotContain("first start");
        verify(email, times(4)).sendEmail(anyString(), anyString(), anyString());
    }

    @Test
    void startsThatEndedBeforeTheirEmailAreInTheNextOne() throws Exception {
        notice().report(Instant.now());
        RestartNotice.Sleeper ended = time -> { throw new InterruptedException(); };
        for (int i = 0; i < 2; i++) {
            try {
                new RestartNotice(email, jdbc, folder.resolve("logs/state.properties"), boot, ended).report(Instant.now());
            } catch (InterruptedException expected) { /* the portal ended while it waited */ }
        }
        notice().report(Instant.now());

        verify(email).sendEmail(eq("first@example.org"), eq("RGUKT Lab Portal: the portal was restarted 3 times"), anyString());
        assertThat(lastText().split("unexpected end", -1)).hasSize(4);
    }

    @Test
    void aNormalStopAndARestartOfTheComputerAreNamed() throws Exception {
        Path state = folder.resolve("logs/state.properties");
        Files.createDirectories(state.getParent());
        Files.writeString(state, "starts=0\nboot=one\nsent=0\nstopped=normally\n");
        notice().report(Instant.now());
        assertThat(lastText()).contains("after a normal stop");
        assertThat(Files.readString(state)).doesNotContain("stopped");

        Files.writeString(boot, "two");
        notice().report(Instant.now());
        assertThat(lastText()).contains("the computer had restarted");
    }

    @Test
    void stoppingLeavesTheMark() throws Exception {
        RestartNotice notice = notice();
        notice.started();
        notice.stopping();
        assertThat(Files.readString(folder.resolve("logs/state.properties"))).contains("stopped=normally");
    }

    @Test
    void aMissingNetworkIsTriedAgainOnlyForThoseWithoutTheEmail() throws Exception {
        when(email.sendEmail(eq("second@example.org"), anyString(), anyString()))
                .thenThrow(new EmailDeliveryException("no network", null, true))
                .thenReturn(EmailSendResult.builder().success(true).build());
        notice().report(Instant.now());

        verify(email, times(1)).sendEmail(eq("first@example.org"), anyString(), anyString());
        verify(email, times(2)).sendEmail(eq("second@example.org"), anyString(), anyString());
        assertThat(waits).containsExactly(Duration.ofMinutes(1));
    }

    @Test
    void aRefusedEmailIsNotSentAgain() throws Exception {
        when(email.sendEmail(anyString(), anyString(), anyString())).thenThrow(new EmailDeliveryException("refused", null));
        notice().report(Instant.now());

        verify(email, times(2)).sendEmail(anyString(), anyString(), anyString());
        assertThat(Files.readString(folder.resolve("logs/state.properties"))).contains("starts=1");
    }

    @Test
    void itIsOffUntilItIsSwitchedOn() {
        ConditionalOnProperty rule = RestartNotice.class.getAnnotation(ConditionalOnProperty.class);
        assertThat(rule.name()).containsExactly("app.mail.restart-notice");
        assertThat(rule.havingValue()).isEqualTo("true");
        assertThat(rule.matchIfMissing()).isFalse();
        verify(email, never()).sendEmail(any(), any(), any());
    }
}
