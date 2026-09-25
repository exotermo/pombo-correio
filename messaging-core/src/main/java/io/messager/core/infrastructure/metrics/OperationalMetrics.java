package io.messager.core.infrastructure.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import org.springframework.stereotype.Component;

/**
 * Business and HTTP metrics exposed to Prometheus. Tag values must stay low-cardinality:
 * never tag with tenant ids, client ids, paths with ids, or any user-provided text.
 */
@Component
public class OperationalMetrics implements io.messager.core.application.OperationalEvents {
    private final MeterRegistry registry;

    public OperationalMetrics(MeterRegistry registry) {
        this.registry = registry;
        preRegister();
    }

    /** Series exist (at 0) from the first scrape so dashboards and rate() alerts never see "no data" for a quiet counter. */
    private void preRegister() {
        for (String use : new String[] {"technical", "integration"}) count("oauth.token.issued", "token_use", use, 0);
        for (String reason : new String[] {"unknown_client", "bad_secret", "integration_inactive"}) count("oauth.token.failed", "reason", reason, 0);
        for (String status : new String[] {"success", "dead"}) count("webhook.deliveries", "status", status, 0);
        for (String reason : new String[] {"http_error", "timeout", "network_error", "blocked"}) count("webhook.delivery.failures", "reason", reason, 0);
        count("webhook.retry", "kind", "scheduled", 0);
        for (io.messager.core.domain.ChannelType type : io.messager.core.domain.ChannelType.values()) {
            count("messages.received", "channel", type.name(), 0);
            count("messages.sent", "channel", type.name(), 0);
            count("messages.failed", "channel", type.name(), 0);
        }
        count("integration.heartbeat", "result", "ok", 0);
        for (String scope : new String[] {"ip", "tenant", "integration", "client_id", "endpoint", "channel", "conversation"}) count("rate.limit.rejections", "scope", scope, 0);
    }

    public void httpRequest(String method, String endpoint, int status, Duration duration) {
        String outcome = status >= 500 ? "5xx" : status >= 400 ? "4xx" : "ok";
        Counter.builder("http.requests").tag("method", method).tag("endpoint", endpoint).tag("status", Integer.toString(status))
            .description("HTTP requests handled").register(registry).increment();
        Timer.builder("http.request.duration").tag("method", method).tag("endpoint", endpoint).tag("outcome", outcome)
            .publishPercentileHistogram().description("HTTP request latency").register(registry).record(duration);
    }

    @Override public void tokenIssued(String tokenUse) { count("oauth.token.issued", "token_use", tokenUse); }
    @Override public void tokenFailed(String reason) { count("oauth.token.failed", "reason", reason); }
    @Override public void webhookDelivery(String status) { count("webhook.deliveries", "status", status); }
    @Override public void webhookFailure(String reason) { count("webhook.delivery.failures", "reason", reason); }
    @Override public void webhookRetry() { count("webhook.retry", "kind", "scheduled"); }
    @Override public void messageReceived(String channel) { count("messages.received", "channel", channel); }
    @Override public void messageSent(String channel) { count("messages.sent", "channel", channel); }
    @Override public void messageFailed(String channel) { count("messages.failed", "channel", channel); }
    @Override public void heartbeat() { count("integration.heartbeat", "result", "ok"); }
    @Override public void channelStatusChange(String channel, String status) {
        Counter.builder("channel.status.changes").tag("channel", channel).tag("status", status).register(registry).increment();
    }
    @Override public void rateLimited(String scope) { count("rate.limit.rejections", "scope", scope); }

    private void count(String name, String tagKey, String tagValue) { count(name, tagKey, tagValue, 1); }

    private void count(String name, String tagKey, String tagValue, double amount) {
        Counter counter = Counter.builder(name).tag(tagKey, tagValue == null ? "unknown" : tagValue).register(registry);
        if (amount > 0) counter.increment(amount);
    }
}
