package com.selva.authportal.security;

import com.selva.authportal.util.LogSafe;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory protection against password guessing.
 *
 * <p>Failures are counted per account and network address together, so one person cannot lock another
 * out from elsewhere. Waiting starts at one minute and doubles up to fifteen. Two wider limits catch
 * guessing spread over many accounts or addresses. They are high because a whole campus can share one
 * address, and an address that has already signed in to an account is never blocked by the account limit.
 */
@Slf4j
@Service
public class LoginRateLimiter {

    static final int MAX_ATTEMPTS = 5;
    static final int MAX_PER_ADDRESS = 300;
    static final int MAX_PER_ACCOUNT = 100;
    private static final long MINUTE = 60_000L;
    private static final long WINDOW = 15 * MINUTE;
    private static final int MAX_RECORDS = 20_000;

    private record Attempts(int count, long last) {
        boolean expired(long now) {
            return now - last > WINDOW;
        }
    }

    private final Map<String, Attempts> attempts = new ConcurrentHashMap<>();
    private final Map<String, Long> knownAddresses = new ConcurrentHashMap<>();

    /** Seconds to wait before another attempt, or 0 when one is allowed now. */
    public long retryAfterSeconds(String account, String address) {
        long now = now();
        String pair = pair(account, address);
        Attempts own = current(pair, now);
        if (own != null && own.count >= MAX_ATTEMPTS) {
            long wait = Math.min(WINDOW, MINUTE << Math.min(4, own.count - MAX_ATTEMPTS));
            long left = own.last + wait - now;
            if (left > 0) return left / 1000 + 1;
        }
        Attempts wide = current("address|" + key(address), now);
        if (wide != null && wide.count >= MAX_PER_ADDRESS) return (wide.last + WINDOW - now) / 1000 + 1;
        Attempts spread = current("account|" + key(account), now);
        if (spread != null && spread.count >= MAX_PER_ACCOUNT && !knownAddresses.containsKey(pair)) {
            return (spread.last + WINDOW - now) / 1000 + 1;
        }
        return 0;
    }

    public void recordFailure(String account, String address) {
        int count = add(pair(account, address));
        add("address|" + key(address));
        int spread = add("account|" + key(account));
        if (count == MAX_ATTEMPTS || spread == MAX_PER_ACCOUNT) {
            log.warn("login_throttled account={} failures_here={} failures_everywhere={}",
                    LogSafe.email(account), count, spread);
        }
    }

    public void recordSuccess(String account, String address) {
        attempts.remove(pair(account, address));
        if (knownAddresses.size() >= MAX_RECORDS) knownAddresses.clear();
        knownAddresses.put(pair(account, address), now());
    }

    /** Clears every count for an account, for example after its password was reset. */
    public void forget(String account) {
        String suffix = "|" + key(account);
        attempts.keySet().removeIf(k -> k.endsWith(suffix));
    }

    public void reset() {
        attempts.clear();
        knownAddresses.clear();
    }

    long now() {
        return System.currentTimeMillis();
    }

    private Attempts current(String key, long now) {
        Attempts found = attempts.get(key);
        return found == null || found.expired(now) ? null : found;
    }

    private int add(String key) {
        long now = now();
        if (attempts.size() >= MAX_RECORDS) attempts.values().removeIf(a -> a.expired(now));
        return attempts.compute(key, (k, a) -> a == null || a.expired(now)
                ? new Attempts(1, now) : new Attempts(a.count + 1, now)).count;
    }

    private static String pair(String account, String address) {
        return key(address) + "|" + key(account);
    }

    private static String key(String value) {
        return value == null ? "" : value.trim().toLowerCase(java.util.Locale.ROOT);
    }
}
