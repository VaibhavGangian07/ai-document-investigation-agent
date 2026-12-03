package com.northwind.investigator.llm;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Sliding-window limiter: at most {@code requestsPerMinute} calls in any 60-second window.
 * Every attempt, including retries, takes a permit, so the provider's limit is never exceeded.
 * Callers wait for a permit up to a maximum; if that is not enough, the call fails instead
 * of exceeding the limit.
 */
public class RequestRateLimiter {

    static final Duration WINDOW = Duration.ofMinutes(1);

    /** Abstraction over sleeping so tests can use a fake clock. */
    @FunctionalInterface
    public interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }

    private final int requestsPerMinute;
    private final Clock clock;
    private final Sleeper sleeper;
    private final Deque<Instant> issued = new ArrayDeque<>();

    public RequestRateLimiter(int requestsPerMinute, Clock clock, Sleeper sleeper) {
        if (requestsPerMinute < 1) {
            throw new IllegalArgumentException("requestsPerMinute must be positive");
        }
        this.requestsPerMinute = requestsPerMinute;
        this.clock = clock;
        this.sleeper = sleeper;
    }

    /**
     * Takes a permit, waiting if necessary.
     *
     * @return true if a permit was taken; false if it would require waiting longer than {@code maxWait}
     */
    public boolean acquire(Duration maxWait) throws InterruptedException {
        Instant deadline = clock.instant().plus(maxWait);
        while (true) {
            Duration wait;
            synchronized (this) {
                Instant now = clock.instant();
                while (!issued.isEmpty() && !issued.peekFirst().plus(WINDOW).isAfter(now)) {
                    issued.pollFirst();
                }
                if (issued.size() < requestsPerMinute) {
                    issued.addLast(now);
                    return true;
                }
                Instant freeAt = issued.peekFirst().plus(WINDOW);
                if (freeAt.isAfter(deadline)) {
                    return false;
                }
                wait = Duration.between(now, freeAt);
            }
            sleeper.sleep(wait.isZero() ? Duration.ofMillis(1) : wait);
        }
    }

    public int requestsPerMinute() {
        return requestsPerMinute;
    }
}
