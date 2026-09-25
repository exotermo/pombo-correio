package io.messager.core.application;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;

/** Exponential backoff with jitter: delay(n) = min(base * factor^(n-1), cap) +/- jitter, n = attempt that just failed (1-based). */
public record RetryPolicy(Duration base, int factor, Duration cap, double jitter, int maxAttempts, int pauseAfterConsecutiveFailures) {
    public static RetryPolicy defaults() { return new RetryPolicy(Duration.ofSeconds(30), 4, Duration.ofHours(6), 0.2, 6, 10); }

    public Duration delayAfter(int failedAttempt) {
        double seconds = base.toSeconds() * Math.pow(factor, Math.max(0, failedAttempt - 1));
        seconds = Math.min(seconds, cap.toSeconds());
        double spread = seconds * jitter;
        double jittered = spread == 0 ? seconds : seconds + ThreadLocalRandom.current().nextDouble(-spread, spread);
        return Duration.ofMillis((long) (Math.max(1, jittered) * 1000));
    }
}
