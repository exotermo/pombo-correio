package io.messager.core.infrastructure.ratelimit;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class RateLimiterBackendsIT {
    @Container static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @Test
    void inMemoryWindowCountsAndResets() throws Exception {
        var limiter = new InMemoryRateLimiter();
        for (int i = 0; i < 3; i++) assertTrue(limiter.tryAcquire("k", 3, Duration.ofSeconds(1)).allowed());
        var rejected = limiter.tryAcquire("k", 3, Duration.ofSeconds(1));
        assertFalse(rejected.allowed());
        assertTrue(rejected.retryAfterSeconds() >= 1);
        assertTrue(limiter.tryAcquire("other", 3, Duration.ofSeconds(1)).allowed(), "keys are independent");
        Thread.sleep(1100);
        assertTrue(limiter.tryAcquire("k", 3, Duration.ofSeconds(1)).allowed(), "window reset");
    }

    @Test
    void redisLimitIsSharedAcrossInstances() {
        String url = "redis://" + REDIS.getHost() + ":" + REDIS.getMappedPort(6379);
        try (var instanceA = new RedisRateLimiter(url, Duration.ofMillis(500)); var instanceB = new RedisRateLimiter(url, Duration.ofMillis(500))) {
            String key = "shared-" + System.nanoTime();
            assertTrue(instanceA.tryAcquire(key, 2, Duration.ofSeconds(30)).allowed());
            assertTrue(instanceB.tryAcquire(key, 2, Duration.ofSeconds(30)).allowed());
            assertFalse(instanceA.tryAcquire(key, 2, Duration.ofSeconds(30)).allowed(), "third call from either instance is over the shared limit");
            assertFalse(instanceB.tryAcquire(key, 2, Duration.ofSeconds(30)).allowed());
            assertEquals("redis", instanceA.backend());
        }
    }

    @Test
    void unreachableRedisFallsBackToMemoryInsteadOfFailing() {
        try (var limiter = new RedisRateLimiter("redis://127.0.0.1:1", Duration.ofMillis(200))) {
            assertTrue(limiter.tryAcquire("k", 1, Duration.ofSeconds(30)).allowed());
            assertFalse(limiter.tryAcquire("k", 1, Duration.ofSeconds(30)).allowed(), "still enforced locally");
            assertTrue(limiter.degraded());
            assertTrue(limiter.backend().contains("memory"));
        }
    }
}
