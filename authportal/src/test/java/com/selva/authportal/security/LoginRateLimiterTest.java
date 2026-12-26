package com.selva.authportal.security;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LoginRateLimiterTest {

    private static final String ACCOUNT = "n210001@rguktn.ac.in";
    private static final String HOME = "10.0.0.1";
    private static final String ELSEWHERE = "10.0.0.2";

    private long now = 1_000_000;
    private final LoginRateLimiter limiter = new LoginRateLimiter() {
        @Override
        long now() {
            return now;
        }
    };

    private void fail(int times, String account, String address) {
        for (int i = 0; i < times; i++) limiter.recordFailure(account, address);
    }

    @Test
    void waitsAfterFiveFailuresAndWaitsLongerEachTime() {
        fail(4, ACCOUNT, HOME);
        assertThat(limiter.retryAfterSeconds(ACCOUNT, HOME)).isZero();
        fail(1, ACCOUNT.toUpperCase(), HOME);
        assertThat(limiter.retryAfterSeconds(ACCOUNT, HOME)).isBetween(1L, 61L);

        now += 61_000;
        assertThat(limiter.retryAfterSeconds(ACCOUNT, HOME)).isZero();
        fail(1, ACCOUNT, HOME);
        assertThat(limiter.retryAfterSeconds(ACCOUNT, HOME)).isBetween(62L, 121L);
        fail(20, ACCOUNT, HOME);
        assertThat(limiter.retryAfterSeconds(ACCOUNT, HOME)).isBetween(122L, 901L);
        now += 16 * 60_000;
        assertThat(limiter.retryAfterSeconds(ACCOUNT, HOME)).isZero();
    }

    @Test
    void someoneElsesFailuresDoNotLockTheOwnerOut() {
        fail(50, ACCOUNT, ELSEWHERE);
        assertThat(limiter.retryAfterSeconds(ACCOUNT, ELSEWHERE)).isPositive();
        assertThat(limiter.retryAfterSeconds(ACCOUNT, HOME)).isZero();
    }

    @Test
    void guessingFromManyAddressesIsStoppedExceptWhereTheOwnerSignsIn() {
        limiter.recordSuccess(ACCOUNT, HOME);
        for (int i = 0; i < LoginRateLimiter.MAX_PER_ACCOUNT; i++) limiter.recordFailure(ACCOUNT, "10.1.0." + i);
        assertThat(limiter.retryAfterSeconds(ACCOUNT, "10.9.9.9")).isPositive();
        assertThat(limiter.retryAfterSeconds(ACCOUNT, HOME)).isZero();
    }

    @Test
    void oneAddressCannotTryEveryAccount() {
        for (int i = 0; i < LoginRateLimiter.MAX_PER_ADDRESS; i++) limiter.recordFailure("user" + i, ELSEWHERE);
        assertThat(limiter.retryAfterSeconds("someone-new", ELSEWHERE)).isPositive();
        assertThat(limiter.retryAfterSeconds("someone-new", HOME)).isZero();
    }

    @Test
    void successAndPasswordResetClearTheCount() {
        fail(5, ACCOUNT, HOME);
        limiter.recordSuccess(ACCOUNT, HOME);
        assertThat(limiter.retryAfterSeconds(ACCOUNT, HOME)).isZero();
        fail(5, ACCOUNT, HOME);
        limiter.forget(ACCOUNT);
        assertThat(limiter.retryAfterSeconds(ACCOUNT, HOME)).isZero();
        assertThat(limiter.retryAfterSeconds(null, null)).isZero();
    }
}
