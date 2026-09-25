package io.messager.core.infrastructure.health;

import io.messager.core.application.CallbackDeliveryRepository;
import io.messager.core.application.CallbackSubscriptionRepository;
import io.messager.core.application.ChannelAdapterRegistry;
import io.messager.core.application.RateLimiter;
import io.messager.core.infrastructure.metrics.WorkerHeartbeats;
import io.messager.core.infrastructure.security.ChannelCredentialCipher;
import io.messager.core.infrastructure.whatsapp.SidecarWhatsAppAdapter;
import java.time.Duration;
import java.time.Instant;
import java.util.stream.Collectors;
import org.flywaydb.core.Flyway;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

/*
 * Readiness = can this instance do useful work. DOWN is reserved for things that make it unfit (database, schema, stuck workers).
 * Degraded-but-serving conditions (rate limiter fell back to memory, sidecar unreachable, plaintext webhook secrets) stay UP with
 * details, and are surfaced through metrics/alerts and the authenticated /api/v1/system/health, so a flapping dependency never
 * gets the whole container killed. Public actuator output is status-only (show-details=never).
 */

/** Both queue workers must have ticked recently; a wedged scheduler thread would silently stop deliveries. */
@Component("workersHealthIndicator")
class WorkersHealthIndicator implements HealthIndicator {
    static final Duration MAX_SILENCE = Duration.ofSeconds(90);
    private final WorkerHeartbeats beats;

    WorkersHealthIndicator(WorkerHeartbeats beats) { this.beats = beats; }

    @Override public Health health() {
        Health.Builder builder = Health.up();
        boolean stuck = false;
        for (String worker : new String[] {"outbound", "callback"}) {
            Duration age = beats.age(worker);
            builder.withDetail(worker, age == null ? "starting" : age.toSeconds() + "s since last tick");
            if (age != null && age.compareTo(MAX_SILENCE) > 0) stuck = true;
        }
        for (String optional : new String[] {"telegram", "email"}) {
            Duration age = beats.age(optional);
            if (age != null) builder.withDetail(optional, age.toSeconds() + "s since last poll");
        }
        return stuck ? Health.down().withDetails(builder.build().getDetails()).build() : builder.build();
    }
}

@Component("callbackQueueHealthIndicator")
class CallbackQueueHealthIndicator implements HealthIndicator {
    private final CallbackDeliveryRepository deliveries;

    CallbackQueueHealthIndicator(CallbackDeliveryRepository deliveries) { this.deliveries = deliveries; }

    @Override public Health health() {
        long pending = deliveries.countPending();
        Instant oldest = deliveries.oldestPendingAvailableAt();
        long lagSeconds = oldest == null ? 0 : Math.max(0, Duration.between(oldest, Instant.now()).toSeconds());
        Health.Builder builder = Health.up().withDetail("pending", pending).withDetail("oldestOverdueSeconds", lagSeconds);
        if (lagSeconds > 900) builder.withDetail("degraded", "deliveries are overdue by more than 15 minutes (paused callbacks or a stalled worker)");
        return builder.build();
    }
}

@Component("encryptionHealthIndicator")
class EncryptionHealthIndicator implements HealthIndicator {
    private final ChannelCredentialCipher cipher;
    private final CallbackSubscriptionRepository subscriptions;

    EncryptionHealthIndicator(ChannelCredentialCipher cipher, CallbackSubscriptionRepository subscriptions) { this.cipher = cipher; this.subscriptions = subscriptions; }

    @Override public Health health() {
        long plaintext = subscriptions.countPlaintextSecrets();
        Health.Builder builder = Health.up().withDetail("credentialKeyConfigured", cipher.configured());
        if (plaintext > 0) builder.withDetail("degraded", plaintext + " webhook secret(s) stored in plaintext; configure MESSAGING_CHANNEL_CREDENTIAL_KEY");
        return builder.build();
    }
}

@Component("migrationsHealthIndicator")
class MigrationsHealthIndicator implements HealthIndicator {
    private final Flyway flyway;

    MigrationsHealthIndicator(Flyway flyway) { this.flyway = flyway; }

    @Override public Health health() {
        var info = flyway.info();
        int pending = info.pending().length;
        var current = info.current();
        Health.Builder builder = pending == 0 ? Health.up() : Health.down();
        return builder.withDetail("currentVersion", current == null ? "none" : current.getVersion().toString()).withDetail("pending", pending).build();
    }
}

@Component("rateLimiterHealthIndicator")
class RateLimiterHealthIndicator implements HealthIndicator {
    private final RateLimiter limiter;

    RateLimiterHealthIndicator(RateLimiter limiter) { this.limiter = limiter; }

    @Override public Health health() {
        Health.Builder builder = Health.up().withDetail("backend", limiter.backend());
        if (limiter.degraded()) builder.withDetail("degraded", "Redis unavailable: limits are enforced per instance only");
        return builder.build();
    }
}

@Component("adaptersHealthIndicator")
class AdaptersHealthIndicator implements HealthIndicator {
    private final ChannelAdapterRegistry adapters;
    private final ObjectProvider<SidecarWhatsAppAdapter> sidecar;

    AdaptersHealthIndicator(ChannelAdapterRegistry adapters, ObjectProvider<SidecarWhatsAppAdapter> sidecar) { this.adapters = adapters; this.sidecar = sidecar; }

    @Override public Health health() {
        Health.Builder builder = Health.up().withDetail("registered", adapters.types().stream().map(Enum::name).sorted().collect(Collectors.joining(",")));
        SidecarWhatsAppAdapter whatsapp = sidecar.getIfAvailable();
        if (whatsapp != null) {
            boolean reachable = whatsapp.reachable();
            builder.withDetail("whatsappSidecar", reachable ? "reachable" : "unreachable");
            if (!reachable) builder.withDetail("degraded", "WhatsApp sidecar is unreachable; other channels keep working");
        }
        return builder.build();
    }
}
