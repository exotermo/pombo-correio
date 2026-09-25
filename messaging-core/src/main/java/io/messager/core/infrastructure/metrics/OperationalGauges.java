package io.messager.core.infrastructure.metrics;

import io.messager.core.application.CallbackDeliveryRepository;
import io.messager.core.application.RateLimiter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import org.springframework.stereotype.Component;

/** Point-in-time gauges evaluated at scrape: queue depth/lag, limiter degradation and worker liveness. */
@Component
public class OperationalGauges {
    public OperationalGauges(MeterRegistry registry, CallbackDeliveryRepository deliveries, RateLimiter limiter, WorkerHeartbeats beats) {
        Gauge.builder("webhook.queue.depth", () -> safe(() -> deliveries.countPending())).description("Webhook deliveries waiting to be sent").register(registry);
        Gauge.builder("webhook.queue.oldest.age.seconds", () -> safe(() -> {
            Instant oldest = deliveries.oldestPendingAvailableAt();
            return oldest == null ? 0 : Math.max(0, Duration.between(oldest, Instant.now()).toSeconds());
        })).description("How overdue the oldest pending webhook delivery is").register(registry);
        Gauge.builder("rate.limiter.degraded", () -> limiter.degraded() ? 1 : 0).description("1 when the shared limiter fell back to per-instance memory").register(registry);
        for (String worker : new String[] {"outbound", "callback", "telegram", "email"}) {
            Gauge.builder("worker.last.tick.age.seconds", () -> {
                Duration age = beats.age(worker);
                return age == null ? -1 : age.toSeconds();
            }).tag("worker", worker).description("Seconds since the worker last ticked (-1 = never)").register(registry);
        }
    }

    private static double safe(java.util.function.LongSupplier supplier) {
        try { return supplier.getAsLong(); } catch (RuntimeException e) { return Double.NaN; }
    }
}
