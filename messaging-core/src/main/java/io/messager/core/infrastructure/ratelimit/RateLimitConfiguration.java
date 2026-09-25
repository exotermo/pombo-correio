package io.messager.core.infrastructure.ratelimit;

import io.messager.core.application.RateLimiter;
import java.time.Duration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(RateLimitProperties.class)
class RateLimitConfiguration {
    /** Redis when MESSAGING_REDIS_URL is set (required for multiple instances); otherwise per-instance memory. */
    @Bean(destroyMethod = "close")
    RateLimiter rateLimiter(RateLimitProperties properties) {
        if (properties.redisUrl().isBlank()) return new InMemoryRateLimiterAdapter();
        return new RedisRateLimiter(properties.redisUrl(), Duration.ofMillis(250));
    }

    /** Adapter so both branches expose close() for destroyMethod. */
    static class InMemoryRateLimiterAdapter extends InMemoryRateLimiter implements AutoCloseable {
        @Override public void close() { }
    }
}
