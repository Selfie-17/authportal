package com.selva.authportal.security;

import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronization;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lightweight, in-memory UserDetails cache designed for low-memory containers.
 * Prevents repetitive database queries on every authenticated API request while
 * maintaining strict security guarantees through immediate programmatic invalidation
 * on role/status changes and a short 2-minute default TTL.
 */
@Slf4j
@Service
public class UserCacheService {

    private static final long CACHE_TTL_MILLIS = 120_000; // 2 minutes

    private record CacheEntry(UserDetails userDetails, long expiresAt) {
        boolean isExpired() {
            return System.currentTimeMillis() > expiresAt;
        }
    }

    private final Map<String, CacheEntry> cache = new ConcurrentHashMap<>();
    private long evictions;

    /** Take this before reading the database, and hand it to {@link #put(String, UserDetails, long)}. */
    public synchronized long stamp() {
        return evictions;
    }

    /** Stores the details unless some account changed since the stamp was taken, because they may be out of date. */
    public synchronized void put(String email, UserDetails userDetails, long stamp) {
        if (stamp == evictions) put(email, userDetails);
    }

    private synchronized void remove(String key) {
        evictions++;
        cache.remove(key);
    }

    /**
     * Retrieves cached UserDetails if present and not expired.
     */
    public UserDetails get(String email) {
        if (email == null) {
            return null;
        }
        String key = email.trim().toLowerCase();
        CacheEntry entry = cache.get(key);
        if (entry == null) {
            return null;
        }
        if (entry.isExpired()) {
            cache.remove(key);
            return null;
        }
        return entry.userDetails();
    }

    /**
     * Stores UserDetails in cache with short TTL.
     */
    public void put(String email, UserDetails userDetails) {
        if (email == null || userDetails == null) {
            return;
        }
        String key = email.trim().toLowerCase();
        long expiresAt = System.currentTimeMillis() + CACHE_TTL_MILLIS;
        cache.put(key, new CacheEntry(userDetails, expiresAt));
        cleanExpiredIfNecessary();
    }

    /**
     * Immediately evicts a user from cache when credentials, roles, or status change.
     */
    public void evict(String email) {
        if (email != null) {
            String key = email.trim().toLowerCase();
            remove(key);
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                // Another request may cache the old row again before this change is committed.
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int status) {
                        remove(key);
                    }
                });
            }
        }
    }

    /**
     * Clears all cached user entries.
     */
    public synchronized void clear() {
        evictions++;
        cache.clear();
    }

    private void cleanExpiredIfNecessary() {
        if (cache.size() > 500) {
            cache.entrySet().removeIf(e -> e.getValue().isExpired());
        }
    }
}
