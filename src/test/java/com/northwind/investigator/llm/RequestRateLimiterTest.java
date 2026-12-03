package com.northwind.investigator.llm;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RequestRateLimiterTest {

    /** Clock that only advances when the limiter "sleeps". */
    static final class FakeClock extends Clock {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        final List<Duration> sleeps = new ArrayList<>();

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }

        void sleep(Duration d) {
            sleeps.add(d);
            now = now.plus(d);
        }
    }

    @Test
    void allowsUpToLimitWithoutWaiting() throws Exception {
        FakeClock clock = new FakeClock();
        RequestRateLimiter limiter = new RequestRateLimiter(3, clock, clock::sleep);
        for (int i = 0; i < 3; i++) {
            assertThat(limiter.acquire(Duration.ZERO)).isTrue();
        }
        assertThat(clock.sleeps).isEmpty();
    }

    @Test
    void waitsUntilOldestRequestLeavesTheWindow() throws Exception {
        FakeClock clock = new FakeClock();
        RequestRateLimiter limiter = new RequestRateLimiter(2, clock, clock::sleep);
        limiter.acquire(Duration.ZERO);
        clock.now = clock.now.plusSeconds(10);
        limiter.acquire(Duration.ZERO);

        assertThat(limiter.acquire(Duration.ofMinutes(2))).isTrue();
        // First request was at t=0, so the third may go at t=60s: waited 50s from t=10s.
        assertThat(clock.sleeps).containsExactly(Duration.ofSeconds(50));
    }

    @Test
    void refusesInsteadOfExceedingTheLimitWhenWaitWouldBeTooLong() throws Exception {
        FakeClock clock = new FakeClock();
        RequestRateLimiter limiter = new RequestRateLimiter(1, clock, clock::sleep);
        limiter.acquire(Duration.ZERO);
        assertThat(limiter.acquire(Duration.ofSeconds(30))).isFalse();
        assertThat(clock.sleeps).isEmpty();
    }

    @Test
    void neverIssuesMoreThanLimitInAnySixtySecondWindow() throws Exception {
        FakeClock clock = new FakeClock();
        RequestRateLimiter limiter = new RequestRateLimiter(5, clock, clock::sleep);
        List<Instant> issued = new ArrayList<>();
        for (int i = 0; i < 23; i++) {
            assertThat(limiter.acquire(Duration.ofMinutes(5))).isTrue();
            issued.add(clock.instant());
            clock.now = clock.now.plusSeconds(3);
        }
        for (Instant start : issued) {
            long inWindow = issued.stream()
                    .filter(t -> !t.isBefore(start) && t.isBefore(start.plusSeconds(60))).count();
            assertThat(inWindow).isLessThanOrEqualTo(5);
        }
    }
}
