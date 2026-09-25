package io.messager.core.infrastructure.ratelimit;

import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.SetArgs;
import io.lettuce.core.api.sync.RedisCommands;
import io.lettuce.core.api.StatefulRedisConnection;
import io.messager.core.application.RateLimiter;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Shared fixed-window limiter (INCR + EXPIRE). When Redis errors or times out, the call falls back to the in-memory
 * limiter for a short cool-off period, so an outage degrades to per-instance limiting instead of taking the API down
 * or silently disabling protection.
 */
public class RedisRateLimiter implements RateLimiter, AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(RedisRateLimiter.class);
    private static final long COOL_OFF_MILLIS = 5_000;

    private final RedisClient client;
    private final StatefulRedisConnection<String, String> connection;
    private final InMemoryRateLimiter fallback = new InMemoryRateLimiter();
    private volatile long redisDownUntil;

    public RedisRateLimiter(String redisUrl, Duration commandTimeout) {
        RedisURI uri = RedisURI.create(redisUrl);
        uri.setTimeout(commandTimeout);
        this.client = RedisClient.create(uri);
        StatefulRedisConnection<String, String> established = null;
        try {
            established = client.connect();
        } catch (RuntimeException e) {
            log.warn("rate limiter could not reach Redis at startup; using in-memory limits until it recovers");
            redisDownUntil = System.currentTimeMillis() + COOL_OFF_MILLIS;
        }
        this.connection = established;
    }

    @Override
    public Decision tryAcquire(String key, int limit, Duration window) {
        if (connection == null || System.currentTimeMillis() < redisDownUntil) return fallback.tryAcquire(key, limit, window);
        try {
            RedisCommands<String, String> redis = connection.sync();
            String redisKey = "messager:rl:" + key;
            Long count = redis.incr(redisKey);
            if (count != null && count == 1L) redis.expire(redisKey, window.toSeconds());
            if (count != null && count <= limit) return Decision.permit();
            Long ttl = redis.ttl(redisKey);
            if (ttl == null || ttl < 0) { redis.expire(redisKey, window.toSeconds()); ttl = window.toSeconds(); }
            return new Decision(false, Math.max(1, ttl));
        } catch (RuntimeException e) {
            redisDownUntil = System.currentTimeMillis() + COOL_OFF_MILLIS;
            log.warn("rate limiter Redis call failed ({}); falling back to in-memory limits", e.getClass().getSimpleName());
            return fallback.tryAcquire(key, limit, window);
        }
    }

    @Override public String backend() { return degraded() ? "memory (redis unavailable)" : "redis"; }
    @Override public boolean degraded() { return connection == null || System.currentTimeMillis() < redisDownUntil; }

    @Override
    public void close() {
        if (connection != null) connection.close();
        client.shutdown();
    }
}
