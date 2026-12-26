package com.selva.authportal.util;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.PatternLayout;
import ch.qos.logback.classic.spi.LoggingEvent;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.support.PropertiesLoaderUtils;

import static org.assertj.core.api.Assertions.assertThat;

/** The configured log pattern shortens addresses in messages and in the errors that libraries write. */
class LogMaskingTest {

    @Test
    void addressesNeverReachTheLogInFull() throws Exception {
        var environment = new org.springframework.core.env.StandardEnvironment(); // the pattern is built from several settings
        environment.getPropertySources().addLast(new org.springframework.core.env.PropertiesPropertySource("application",
                PropertiesLoaderUtils.loadProperties(new FileSystemResource("src/main/resources/application.properties"))));
        String pattern = environment.getRequiredProperty("logging.pattern.console");
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        PatternLayout layout = new PatternLayout();
        layout.setContext(context);
        layout.getInstanceConverterMap().put("wEx", org.springframework.boot.logging.logback.WhitespaceThrowableProxyConverter::new);
        layout.setPattern(pattern);
        layout.start();
        Exception cause = new IllegalStateException("refused n290001@rguktn.ac.in; Duplicate entry 'n290002@rguktn.ac.in' for key 'users.email'");
        String line = layout.doLayout(new LoggingEvent("test", context.getLogger("test"), ch.qos.logback.classic.Level.ERROR,
                "could not save teacher.name@example.test, user_id=42", new RuntimeException("failed", cause), null));
        assertThat(line).contains("te***@example.test", "n***@rguktn.ac.in", "Duplicate entry (hidden) for key 'users.email'", "user_id=42", "Caused by", "LogMaskingTest")
                .doesNotContain("n290001", "n290002", "teacher.name");
        assertThat(line.split("Caused by", -1)).hasSize(2);
    }
}
