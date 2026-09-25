package io.messager.core.application;

import java.time.Duration;

/** Fixed-window counter. Implementations must be safe across threads; distributed ones across instances. */
public interface RateLimiter {
    Decision tryAcquire(String key, int limit, Duration window);

    /** @param retryAfterSeconds seconds until the current window ends (only meaningful when rejected) */
    record Decision(boolean allowed, long retryAfterSeconds) {
        public static Decision permit() { return new Decision(true, 0); }
    }

    /** Human-readable backend state for health checks, e.g. "redis" or "memory (redis unavailable)". */
    default String backend() { return "memory"; }
    default boolean degraded() { return false; }
}
