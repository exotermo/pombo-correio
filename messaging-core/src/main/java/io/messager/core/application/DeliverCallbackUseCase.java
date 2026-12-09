package io.messager.core.application;

import io.messager.core.domain.AuditEvent;
import io.messager.core.domain.CallbackDelivery;
import io.messager.core.domain.CallbackDeliveryId;
import io.messager.core.domain.CallbackSubscription;
import io.messager.core.domain.JobStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

/**
 * Worker job body for one webhook delivery attempt: claim, sign, send, record the attempt, then either finish,
 * schedule an exponential-backoff retry, or dead-letter. Consecutive failures auto-pause the subscription so a
 * dead endpoint stops consuming worker capacity; a manual resume/retry restores it.
 */
public class DeliverCallbackUseCase {
    private static final Logger log = LoggerFactory.getLogger(DeliverCallbackUseCase.class);
    private static final Duration LEASE_DURATION = Duration.ofMinutes(2);

    private final CallbackDeliveryRepository deliveries;
    private final CallbackSubscriptionRepository subscriptions;
    private final IntegrationRepository integrations;
    private final CallbackHttpSender sender;
    private final AuditEventRepository audit;
    private final OperationalEvents events;
    private final RetryPolicy retryPolicy;
    private OfflineNoticeService offlineNotices;

    /** Optional: answer the person when the consumer is down (see {@link OfflineNoticeService}). */
    public DeliverCallbackUseCase withOfflineNotices(OfflineNoticeService offlineNotices) { this.offlineNotices = offlineNotices; return this; }
    private final String workerId;

    public DeliverCallbackUseCase(CallbackDeliveryRepository deliveries, CallbackSubscriptionRepository subscriptions, IntegrationRepository integrations,
                                  CallbackHttpSender sender, AuditEventRepository audit, OperationalEvents events, RetryPolicy retryPolicy, String workerId) {
        this.deliveries = deliveries; this.subscriptions = subscriptions; this.integrations = integrations; this.sender = sender;
        this.audit = audit; this.events = events; this.retryPolicy = retryPolicy; this.workerId = workerId;
    }

    public void process(CallbackDeliveryId jobId) {
        var claimed = deliveries.claim(jobId, workerId, LEASE_DURATION);
        if (claimed.isEmpty()) return;
        deliveries.markRunning(jobId);

        CallbackDelivery delivery = claimed.get();
        CallbackSubscription subscription = subscriptions.findById(delivery.callbackSubscriptionId()).orElse(null);
        if (subscription == null) {
            deliveries.markFailed(jobId, "callback subscription no longer exists");
            return;
        }
        if (!subscription.active() || integrationInactive(subscription)) {
            deliveries.release(jobId);
            return;
        }

        int attemptNo = delivery.attempt() + 1;
        Instant started = Instant.now();
        String requestId = delivery.requestId() != null ? delivery.requestId() : UUID.randomUUID().toString();
        MDC.put("tenant_id", subscription.tenantId().value().toString());
        try {
            var result = sender.send(new CallbackHttpSender.Request(subscription.url(), subscription.secret(), delivery.payload(), delivery.id().value().toString(),
                attemptNo, started.getEpochSecond(), requestId, subscription.contractVersion(), delivery.eventType(), subscription.id().value()));
            deliveries.recordAttempt(new CallbackDeliveryRepository.Attempt(UUID.randomUUID(), delivery.id().value(), attemptNo, started, result.durationMs(), "SUCCESS", result.statusCode(), null, requestId));
            deliveries.markDone(jobId, result.statusCode());
            subscriptions.recordSuccess(subscription.id());
            events.webhookDelivery("success");
            if (offlineNotices != null && result.body() != null) offlineNotices.reply(subscription, delivery, result.body());
        } catch (CallbackHttpSender.SendFailedException failure) {
            handleFailure(delivery, subscription, attemptNo, started, requestId, failure);
        } finally {
            MDC.remove("tenant_id");
        }
    }

    private void handleFailure(CallbackDelivery delivery, CallbackSubscription subscription, int attemptNo, Instant started, String requestId,
                               CallbackHttpSender.SendFailedException failure) {
        deliveries.recordAttempt(new CallbackDeliveryRepository.Attempt(UUID.randomUUID(), delivery.id().value(), attemptNo, started, failure.durationMs(),
            failure.outcome().name(), failure.statusCode(), failure.getMessage(), requestId));
        JobStatus outcome = deliveries.retryOrDead(delivery.id(), failure.getMessage(), retryPolicy.delayAfter(attemptNo), failure.statusCode());
        events.webhookFailure(failure.outcome().name().toLowerCase());
        if (outcome == JobStatus.RETRY) events.webhookRetry(); else events.webhookDelivery("dead");
        if (offlineNotices != null) {
            if (attemptNo == 1) offlineNotices.notify(subscription, delivery, OfflineNoticeService.Kind.FIRST_FAILURE);
            if (outcome != JobStatus.RETRY) offlineNotices.notify(subscription, delivery, OfflineNoticeService.Kind.GAVE_UP);
        }
        log.warn("webhook delivery {} attempt {} failed ({}), outcome {}", delivery.id().value(), attemptNo, failure.outcome(), outcome);

        int failures = subscriptions.recordFailure(subscription.id());
        if (subscription.active() && failures >= retryPolicy.pauseAfterConsecutiveFailures()) {
            subscriptions.pause(subscription.id(), "AUTO_CONSECUTIVE_FAILURES");
            audit.append(AuditEvent.outcome(subscription.tenantId(), "CALLBACK_AUTO_PAUSED", "CALLBACK", subscription.id().value().toString(), "system",
                "Paused after " + failures + " consecutive failed attempts", AuditEvent.FAILURE, "endpoint unhealthy"));
        }
    }

    private boolean integrationInactive(CallbackSubscription subscription) {
        if (subscription.integrationId() == null) return false;
        return integrations.findByIdForTenant(subscription.integrationId(), subscription.tenantId()).map(i -> !i.active()).orElse(true);
    }
}
