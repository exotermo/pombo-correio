package io.messager.core.infrastructure.callback;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.messager.core.application.AuditEventRepository;
import io.messager.core.application.CallbackHttpSender;
import io.messager.core.application.CallbackSubscriptionRepository;
import io.messager.core.domain.AuditEvent;
import io.messager.core.domain.CallbackSubscription;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * A callback auto-paused after consecutive failures (the consumer was down) used to stay paused until someone clicked
 * "Resume" — a consumer restart silently killed it. Every 2 minutes this probes each AUTO-paused callback with the same
 * signed test event the dashboard's "Test" sends; a 2xx resumes it (queued events then flow again). A manual pause is
 * never touched.
 */
@Component
public class CallbackAutoResumeJob {
    static final String AUTO_REASON = "AUTO_CONSECUTIVE_FAILURES";
    private static final Logger log = LoggerFactory.getLogger(CallbackAutoResumeJob.class);

    private final CallbackSubscriptionRepository subscriptions;
    private final CallbackHttpSender sender;
    private final AuditEventRepository audit;
    private final ObjectMapper mapper;

    public CallbackAutoResumeJob(CallbackSubscriptionRepository subscriptions, CallbackHttpSender sender, AuditEventRepository audit, ObjectMapper mapper) {
        this.subscriptions = subscriptions; this.sender = sender; this.audit = audit; this.mapper = mapper;
    }

    @Scheduled(fixedDelayString = "${messaging.webhook.auto-resume-interval-ms:120000}", initialDelay = 60_000)
    public void probe() {
        for (CallbackSubscription s : subscriptions.findPausedWithReason(AUTO_REASON)) {
            if (healthy(s)) {
                subscriptions.resume(s.tenantId(), s.id());
                audit.append(AuditEvent.of(s.tenantId(), "CALLBACK_AUTO_RESUMED", "CALLBACK", s.id().value().toString(), "system",
                    "Resumed automatically: the endpoint answered the test event again"));
                log.info("callback {} resumed automatically", s.id().value());
            }
        }
    }

    boolean healthy(CallbackSubscription s) {
        try {
            boolean v2 = s.contractVersion() >= 2;
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("eventId", UUID.randomUUID().toString());
            body.put("eventType", v2 ? "WEBHOOK_TEST" : "webhook_test");
            body.put("tenantId", s.tenantId().value().toString());
            body.put("integrationId", s.integrationId() == null ? null : s.integrationId().toString());
            body.put("requestId", "auto-resume");
            body.put("sentAt", Instant.now().toString());
            var r = sender.send(new CallbackHttpSender.Request(s.url(), s.secret(), mapper.writeValueAsString(body),
                "auto-resume-" + UUID.randomUUID(), 1, Instant.now().getEpochSecond(), "auto-resume", s.contractVersion(), (String) body.get("eventType"), s.id().value()));
            return r.statusCode() / 100 == 2;
        } catch (Exception e) {
            return false;    // still down: try again on the next round
        }
    }
}
