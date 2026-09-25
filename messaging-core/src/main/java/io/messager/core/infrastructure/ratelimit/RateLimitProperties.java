package io.messager.core.infrastructure.ratelimit;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** All limits are per {@code windowSeconds} (60 by default) and overridable through MESSAGING_RATE_LIMIT_* environment variables. */
@ConfigurationProperties("messaging.rate-limit")
public record RateLimitProperties(
    @DefaultValue("true") boolean enabled,
    @DefaultValue("") String redisUrl,
    @DefaultValue("60") int windowSeconds,
    @DefaultValue("30") int retryAfterSeconds,
    @DefaultValue("300") int ipPerMinute,
    @DefaultValue("1200") int tenantPerMinute,
    @DefaultValue("600") int integrationPerMinute,
    @DefaultValue("30") int oauthTokenPerMinute,
    @DefaultValue("10") int loginPerMinute,
    @DefaultValue("5") int passwordResetPerMinute,
    @DefaultValue("10") int invitePerMinute,
    @DefaultValue("10") int adminPerMinute,
    @DefaultValue("10") int integrationAdminPerMinute,
    @DefaultValue("30") int callbacksPerMinute,
    @DefaultValue("120") int messagesPerMinute,
    @DefaultValue("30") int heartbeatPerMinute,
    @DefaultValue("120") int channelPerMinute,
    @DefaultValue("20") int outboundPerMinute) { }
