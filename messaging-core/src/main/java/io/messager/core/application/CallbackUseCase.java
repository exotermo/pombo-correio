package io.messager.core.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.messager.core.domain.AuditEvent;
import io.messager.core.domain.CallbackDelivery;
import io.messager.core.domain.CallbackSubscription;
import io.messager.core.domain.CallbackSubscriptionId;
import io.messager.core.domain.TenantId;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;

/** Tenant-scoped management of webhook subscriptions. Every mutation is audited; the secret is only ever returned by create/rotate. */
public class CallbackUseCase {
    private static final SecureRandom RANDOM = new SecureRandom();

    private final CallbackSubscriptionRepository subscriptions;
    private final CallbackDeliveryRepository deliveries;
    private final IntegrationRepository integrations;
    private final AuditEventRepository audit;
    private final WebhookUrlPolicy urlPolicy;
    private final RetryPolicy retryPolicy;
    private final ObjectMapper json;

    public CallbackUseCase(CallbackSubscriptionRepository subscriptions, CallbackDeliveryRepository deliveries, IntegrationRepository integrations,
                           AuditEventRepository audit, WebhookUrlPolicy urlPolicy, RetryPolicy retryPolicy, ObjectMapper json) {
        this.subscriptions = subscriptions; this.deliveries = deliveries; this.integrations = integrations; this.audit = audit;
        this.urlPolicy = urlPolicy; this.retryPolicy = retryPolicy; this.json = json;
    }

    @Transactional
    public CallbackSubscription register(TenantId tenantId, String url, String description, UUID integrationId, Integer contractVersion, String actor) {
        String safeUrl = urlPolicy.validate(url);
        int version = contractVersion == null ? 1 : contractVersion;
        if (version != 1 && version != 2) throw new ApiProblem(HttpStatus.UNPROCESSABLE_ENTITY, "invalid_contract_version", "contractVersion must be 1 or 2");
        if (integrationId != null) {
            if (integrations.findByIdForTenant(integrationId, tenantId).isEmpty()) throw new java.util.NoSuchElementException("integration not found");
            version = 2; // integration-bound webhooks always use the timestamped contract
        }
        CallbackSubscription created = subscriptions.save(CallbackSubscription.create(tenantId, safeUrl, newSecret(), integrationId, description == null ? "" : description, version));
        audit.append(AuditEvent.of(tenantId, "CALLBACK_REGISTERED", "CALLBACK", created.id().value().toString(), actor, "Webhook registered (contract v" + version + ")"));
        return created;
    }

    @Transactional
    public CallbackSubscription update(TenantId tenantId, CallbackSubscriptionId id, String url, String description, Integer contractVersion, String actor) {
        CallbackSubscription current = require(tenantId, id);
        String nextUrl = url == null ? current.url() : urlPolicy.validate(url);
        int nextVersion = contractVersion == null ? current.contractVersion() : contractVersion;
        if (nextVersion < current.contractVersion() || (nextVersion != 1 && nextVersion != 2))
            throw new ApiProblem(HttpStatus.UNPROCESSABLE_ENTITY, "invalid_contract_version", "contractVersion can only be upgraded to 2");
        subscriptions.update(tenantId, id, nextUrl, description == null ? current.description() : description, nextVersion);
        audit.append(AuditEvent.of(tenantId, "CALLBACK_UPDATED", "CALLBACK", id.value().toString(), actor,
            "Webhook updated" + (nextVersion != current.contractVersion() ? " (contract upgraded to v" + nextVersion + ")" : "")));
        return require(tenantId, id);
    }

    @Transactional
    public CallbackSubscription pause(TenantId tenantId, CallbackSubscriptionId id, String actor) {
        require(tenantId, id);
        subscriptions.pause(id, "MANUAL");
        audit.append(AuditEvent.of(tenantId, "CALLBACK_PAUSED", "CALLBACK", id.value().toString(), actor, "Webhook paused"));
        return require(tenantId, id);
    }

    @Transactional
    public CallbackSubscription resume(TenantId tenantId, CallbackSubscriptionId id, String actor) {
        require(tenantId, id);
        subscriptions.resume(tenantId, id);
        audit.append(AuditEvent.of(tenantId, "CALLBACK_RESUMED", "CALLBACK", id.value().toString(), actor, "Webhook resumed"));
        return require(tenantId, id);
    }

    @Transactional
    public CallbackSubscription rotateSecret(TenantId tenantId, CallbackSubscriptionId id, String actor) {
        require(tenantId, id);
        String secret = newSecret();
        subscriptions.replaceSecret(tenantId, id, secret);
        audit.append(AuditEvent.of(tenantId, "CALLBACK_SECRET_ROTATED", "CALLBACK", id.value().toString(), actor, "Webhook signing secret rotated"));
        CallbackSubscription updated = require(tenantId, id);
        return new CallbackSubscription(updated.id(), updated.tenantId(), updated.url(), secret, updated.createdAt(), updated.integrationId(), updated.description(),
            updated.status(), updated.contractVersion(), updated.consecutiveFailures(), updated.pausedReason(), updated.pausedAt(), updated.updatedAt());
    }

    /** Enqueues a WEBHOOK_TEST delivery (never a synchronous HTTP call inside the API request). */
    @Transactional
    public UUID test(TenantId tenantId, CallbackSubscriptionId id, String actor, String requestId) {
        CallbackSubscription subscription = require(tenantId, id);
        if (!subscription.active()) throw new ApiProblem(HttpStatus.CONFLICT, "callback_paused", "resume the webhook before sending a test");
        Map<String, Object> body = new LinkedHashMap<>();
        UUID eventId = UUID.randomUUID();
        boolean v2 = subscription.contractVersion() >= 2;
        body.put("eventId", eventId.toString());
        body.put("eventType", v2 ? "WEBHOOK_TEST" : "webhook_test");
        body.put("tenantId", tenantId.value().toString());
        body.put("integrationId", subscription.integrationId() == null ? null : subscription.integrationId().toString());
        body.put("requestId", requestId);
        body.put("sentAt", Instant.now().toString());
        CallbackDelivery delivery = CallbackDelivery.pending(id, (String) body.get("eventType"), write(body), null, requestId, 1);
        deliveries.insertIfAbsent(delivery);
        audit.append(AuditEvent.of(tenantId, "CALLBACK_TEST_SENT", "CALLBACK", id.value().toString(), actor, "Test event queued: " + delivery.id().value()));
        return delivery.id().value();
    }

    @Transactional
    public int retry(TenantId tenantId, CallbackSubscriptionId id, UUID deliveryId, String actor) {
        require(tenantId, id);
        int requeued = deliveries.requeueDead(id, deliveryId);
        audit.append(AuditEvent.of(tenantId, "CALLBACK_RETRY_REQUESTED", "CALLBACK", id.value().toString(), actor, requeued + " delivery(ies) requeued"));
        return requeued;
    }

    public CallbackSubscription require(TenantId tenantId, CallbackSubscriptionId id) {
        return subscriptions.findByIdForTenant(id, tenantId).orElseThrow(() -> new java.util.NoSuchElementException("callback not found"));
    }

    public RetryPolicy retryPolicy() { return retryPolicy; }

    private String write(Object value) {
        try { return json.writeValueAsString(value); } catch (JsonProcessingException e) { throw new IllegalStateException(e); }
    }

    private static String newSecret() {
        byte[] buffer = new byte[32];
        RANDOM.nextBytes(buffer);
        return "whsec_" + Base64.getUrlEncoder().withoutPadding().encodeToString(buffer);
    }
}
