package io.messager.core.infrastructure.ratelimit;

import io.messager.core.application.RateLimiter;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;

/** Per-instance limiter: the development default and the fallback when Redis is unreachable. */
public class InMemoryRateLimiter implements RateLimiter {
    private record Window(long resetAtMillis, int count) { }

    private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();

    @Override
    public Decision tryAcquire(String key, int limit, Duration window) {
        long now = System.currentTimeMillis();
        if (windows.size() > 50_000) windows.values().removeIf(w -> w.resetAtMillis() <= now);
        Window updated = windows.compute(key, (k, current) ->
            current == null || current.resetAtMillis() <= now ? new Window(now + window.toMillis(), 1) : new Window(current.resetAtMillis(), current.count() + 1));
        if (updated.count() <= limit) return Decision.permit();
        return new Decision(false, Math.max(1, (updated.resetAtMillis() - now + 999) / 1000));
    }
}
