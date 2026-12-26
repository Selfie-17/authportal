package com.selva.authportal;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.PatternLayout;
import ch.qos.logback.classic.spi.LoggingEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.support.PropertiesLoaderUtils;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Personal data and secrets never reach a log line, wherever they come from; what helps to find a fault stays.
 * Uses the log pattern of the real application settings.
 */
class LoggingPrivacyTest {

    private final PatternLayout layout = new PatternLayout();
    private final LoggerContext context = new LoggerContext();
    private final StringBuilder output = new StringBuilder();
    private final Output log = new Output();

    @BeforeEach
    void setUp() throws Exception {
        var environment = new StandardEnvironment();
        environment.getPropertySources().addLast(new PropertiesPropertySource("application",
                PropertiesLoaderUtils.loadProperties(new FileSystemResource(Path.of("src/main/resources/application.properties")))));
        context.setMDCAdapter(new ch.qos.logback.classic.util.LogbackMDCAdapter());
        layout.setContext(context);
        // %wEx is Spring Boot's own form of %ex.
        layout.setPattern(environment.getRequiredProperty("logging.pattern.console").replace("%wEx", "%ex"));
        layout.start();
        assertThat(layout.isStarted()).isTrue();
        assertThat(context.getStatusManager().getCopyOfStatusList()).noneMatch(s -> s.getLevel() >= ch.qos.logback.core.status.Status.WARN);
    }

    private class Output {
        void warn(String message, Object... values) {
            output.append(layout.doLayout(new LoggingEvent("", context.getLogger("test"), Level.WARN, message, null, values)));
        }

        void error(String message, Throwable error) {
            output.append(layout.doLayout(new LoggingEvent("", context.getLogger("test"), Level.ERROR, message, error, null)));
        }
    }

    @Test
    void messagesHidePersonalDataAndSecrets() {
        log.warn("student N290001 mail n290001@rguktn.ac.in password=Hunter-2-secret token: abc.def.ghi {}",
                "{\"api_key\":\"AIzaSyntheticKey\",\"refresh_token\":\"1//0synthetic\",\"otp\": \"481516\"}");
        log.warn("header Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.c2lnbmF0dXJl and Basic dXNlcjpwYXNzd29yZA==");
        log.warn("jdbc:mysql://127.0.0.1/db?user=root&password=Db-Secret-1&useSSL=true");
        log.warn("password=Ab,cd1;tail&more next=1 {\"secret\": \"two words, tail\",\"id\":7}");
        assertThat(output.toString()).contains("next=1", "\"id\":7").doesNotContain("cd1", "tail", "more", "words");
        assertThat(output.toString()).contains("N***", "(hidden)").doesNotContain("N290001", "n290001", "Hunter-2", "abc.def", "AIzaSynthetic", "0synthetic",
                "481516", "eyJzdWIi", "dXNlcjpw", "Db-Secret-1");
    }

    @Test
    void nestedCausesOfLibrariesAreHiddenAndTheFaultCanStillBeFound() {
        var driver = new java.sql.SQLIntegrityConstraintViolationException("Duplicate entry 'Asha Kumari-N290001' for key 'uq_feedback_identity'");
        var number = new NumberFormatException("For input string: \"my private answer\"");
        number.addSuppressed(new IllegalStateException("login failed for n290002@rguktn.ac.in with secret=Nested-Secret"));
        var outer = new IllegalStateException("could not execute statement for N290001", new RuntimeException(driver));
        outer.addSuppressed(number);
        context.getMDCAdapter().put("requestId", "req-synthetic-7");
        try {
            log.error("request result=failed code=DATA_CONFLICT status=409 duration_ms=12", outer);
        } finally {
            context.getMDCAdapter().remove("requestId");
        }
        assertThat(output.toString()).doesNotContain("Asha", "N290001", "private answer", "n290002", "Nested-Secret");
        assertThat(output.toString()).contains("req-synthetic-7", "code=DATA_CONFLICT", "status=409", "duration_ms=12", "SQLIntegrityConstraintViolationException",
                "uq_feedback_identity", "NumberFormatException", "LoggingPrivacyTest.java");
    }

    @Test
    void ordinaryLinesStayAsTheyAre() {
        log.warn("email_failed recipientId=100640 type=EmailDeliveryException gmail_token_refresh_failed code=CONCURRENT_CHANGE job 1b2c3d4e-0000-4000-8000-a12345678901");
        assertThat(output.toString()).contains("email_failed recipientId=100640 type=EmailDeliveryException gmail_token_refresh_failed code=CONCURRENT_CHANGE job 1b2c3d4e-0000-4000-8000-a12345678901");
    }
}
