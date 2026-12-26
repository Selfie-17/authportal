package com.selva.authportal.testsupport;

import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Stops every Spring test context before any bean, connection pool or Flyway migration is created
 * unless it targets the disposable local test database.
 */
public class TestIsolationGuard implements ApplicationContextInitializer<ConfigurableApplicationContext>, Ordered {

    private static final Pattern LOCAL_TEST_URL = Pattern.compile(
            "jdbc:mysql://(?:127\\.0\\.0\\.1|localhost):(\\d{2,5})/(authportal_test[a-z0-9_]*)(?:\\?[^#]*)?");
    /** The usual port of an installed MySQL service, which may hold real data. */
    private static final int DEFAULT_MYSQL_PORT = 3306;
    private static final List<String> MUST_BE_BLANK = List.of(
            "spring.mail.username", "spring.mail.password", "app.mail.gmail.refresh-token",
            "app.tutor.gemini-api-key", "app.tutor.ollama-url");

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    @Override
    public void initialize(ConfigurableApplicationContext context) {
        check(context.getEnvironment());
    }

    static void check(Environment env) {
        requireLocalTestDatabase("spring.datasource.url", env.getProperty("spring.datasource.url"));
        for (String optional : List.of("spring.datasource.hikari.jdbc-url", "spring.flyway.url")) {
            String url = env.getProperty(optional);
            if (url != null) requireLocalTestDatabase(optional, url);
        }
        for (String key : MUST_BE_BLANK) {
            String value = env.getProperty(key);
            if (value != null && !value.isBlank()) refuse(key + " must be blank");
        }
        if (env instanceof ConfigurableEnvironment configurable) {
            configurable.getPropertySources().forEach(source -> {
                if (source.getName().contains(".env")) refuse("a .env file was loaded");
            });
        }
    }

    static void requireLocalTestDatabase(String key, String url) {
        Matcher matcher = url == null ? null : LOCAL_TEST_URL.matcher(url);
        if (matcher == null || !matcher.matches() || Integer.parseInt(matcher.group(1)) == DEFAULT_MYSQL_PORT) {
            // The value is not printed: it may hold production details.
            refuse(key + " is not a disposable local authportal_test database");
        }
    }

    private static void refuse(String reason) {
        throw new IllegalStateException("Tests refused to start: " + reason
                + ". Run them with scripts/test-backend.ps1.");
    }
}
