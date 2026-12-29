package com.selva.authportal.controller;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Map;

/**
 * Public health check endpoint for monitoring and connectivity verification.
 */
@lombok.extern.slf4j.Slf4j
@RestController
public class HealthController {

    private final javax.sql.DataSource dataSource;
    private volatile long checkedAt;
    private volatile boolean ready;

    public HealthController(@org.springframework.lang.Nullable javax.sql.DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /** Whether requests can be served now. The answer is reused for a few seconds so callers cannot load the database. */
    @GetMapping("/health/ready")
    public ResponseEntity<Map<String, Object>> readiness() {
        synchronized (this) {
            if (System.currentTimeMillis() - checkedAt > 5_000) {
                ready = databaseAnswers();
                checkedAt = System.currentTimeMillis();
            }
        }
        return ResponseEntity.status(ready ? 200 : 503).body(Map.of("status", ready ? "READY" : "NOT_READY"));
    }

    private boolean databaseAnswers() {
        try (var connection = dataSource.getConnection()) {
            return connection.isValid(2);
        } catch (java.sql.SQLException | RuntimeException e) {
            log.error("readiness database=unavailable type={}", e.getClass().getSimpleName());
            return false;
        }
    }

    /** Whether the application is running. */
    @GetMapping("/health")
    public ResponseEntity<Map<String, Object>> healthCheck() {
        return ResponseEntity.ok(Map.of(
                "status", "UP",
                "timestamp", Instant.now().toString(),
                "service", "authportal",
                "version", java.util.Objects.requireNonNullElse(getClass().getPackage().getImplementationVersion(), "development")
        ));
    }
}
