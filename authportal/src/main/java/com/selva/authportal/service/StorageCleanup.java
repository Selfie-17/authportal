package com.selva.authportal.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/** Deletes stored files that nothing uses any more. A file that cannot be deleted is remembered and tried again. */
@Slf4j
@Component
@RequiredArgsConstructor
public class StorageCleanup {

    private static final long HOUR = 3_600_000;

    private final StorageService storage;
    private final NamedParameterJdbcTemplate jdbc;

    /** Waits for the current transaction to be saved; without one, deletes at once. */
    public void afterCommit(Collection<String> keys) {
        afterCommit(keys, key -> true);
    }

    /** As above, but asks again after the save whether each file is really unused. */
    public void afterCommit(Collection<String> keys, Predicate<String> isUnused) {
        List<String> unused = List.copyOf(keys);
        if (unused.isEmpty()) return;
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            delete(only(unused, isUnused));
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                delete(only(unused, isUnused));
            }
        });
    }

    /** When the check itself fails the file is kept: a lost file is worse than a left-over one. */
    private static List<String> only(List<String> keys, Predicate<String> isUnused) {
        try {
            return keys.stream().filter(isUnused).toList();
        } catch (RuntimeException e) {
            log.error("storage_cleanup result=not_checked files={}", keys.size(), e);
            return List.of();
        }
    }

    /** Never fails the caller: a file left behind only wastes space. */
    public void delete(Collection<String> keys) {
        for (String key : keys) {
            if (tryDelete(key)) continue;
            try {
                long now = System.currentTimeMillis();
                jdbc.update("""
                        INSERT INTO storage_cleanup(storage_key, created_ms, next_try_ms) VALUES (:key, :now, :next)
                        ON DUPLICATE KEY UPDATE attempts = attempts + 1, next_try_ms = :next
                        """, Map.of("key", key, "now", now, "next", now + HOUR));
            } catch (RuntimeException e) {
                log.error("storage_cleanup result=not_recorded", e);
            }
        }
    }

    private boolean tryDelete(String key) {
        try {
            storage.deleteFile(key);
            return true;
        } catch (IOException | RuntimeException e) {
            log.warn("storage_cleanup result=failed type={}", e.getClass().getSimpleName());
            return false;
        }
    }

    @Scheduled(initialDelayString = "${app.storage.cleanup-ms:600000}", fixedDelayString = "${app.storage.cleanup-ms:600000}")
    public void retry() {
        List<String> due = jdbc.queryForList("""
                SELECT storage_key FROM storage_cleanup WHERE next_try_ms <= :now ORDER BY next_try_ms LIMIT 100
                """, Map.of("now", System.currentTimeMillis()), String.class);
        for (String key : due) {
            if (tryDelete(key)) {
                jdbc.update("DELETE FROM storage_cleanup WHERE storage_key = :key", Map.of("key", key));
            } else {
                jdbc.update("UPDATE storage_cleanup SET attempts = attempts + 1, next_try_ms = :next WHERE storage_key = :key",
                        Map.of("key", key, "next", System.currentTimeMillis() + 24 * HOUR));
            }
        }
    }
}
