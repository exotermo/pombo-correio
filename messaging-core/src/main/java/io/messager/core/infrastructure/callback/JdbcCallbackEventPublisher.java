package io.messager.core.infrastructure.callback;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.messager.core.application.CallbackDeliveryRepository;
import io.messager.core.application.CallbackEventPublisher;
import io.messager.core.application.CallbackSubscriptionRepository;
import io.messager.core.application.IntegrationRepository;
import io.messager.core.application.RetryPolicy;
import io.messager.core.domain.CallbackDelivery;
import io.messager.core.domain.CallbackSubscription;
import io.messager.core.domain.ChannelIdentity;
import io.messager.core.domain.Contact;
import io.messager.core.domain.InboundMessage;
import io.messager.core.domain.Integration;
import io.messager.core.infrastructure.web.RequestMetadata;
import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Inbound message -> persisted domain event -> one durable delivery per eligible subscription. Legacy subscriptions
 * (contract 1) keep the original "inbound_message" body; contract 2 gets the MESSAGE_RECEIVED envelope. A subscription
 * bound to an integration only receives events while that integration is ACTIVE and holds both messages:receive and
 * callbacks:receive.
 */
@Component
public class JdbcCallbackEventPublisher implements CallbackEventPublisher {
    static final String LEGACY_TYPE = "inbound_message";
    static final String EVENT_TYPE = "MESSAGE_RECEIVED";

    private final CallbackSubscriptionRepository subscriptions;
    private final CallbackDeliveryRepository deliveries;
    private final IntegrationRepository integrations;
    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final RetryPolicy retryPolicy;

    public JdbcCallbackEventPublisher(CallbackSubscriptionRepository subscriptions, CallbackDeliveryRepository deliveries, IntegrationRepository integrations,
                                      JdbcTemplate jdbc, ObjectMapper objectMapper, RetryPolicy retryPolicy) {
        this.subscriptions = subscriptions; this.deliveries = deliveries; this.integrations = integrations; this.jdbc = jdbc;
        this.objectMapper = objectMapper; this.retryPolicy = retryPolicy;
    }

    @Override
    public void publishInboundMessage(ChannelIdentity channel, Contact contact, InboundMessage message) {
        publishInboundMessage(channel, contact, message, List.of());
    }

    @Override
    @Transactional
    public void publishInboundMessage(ChannelIdentity channel, Contact contact, InboundMessage message,
                                      List<io.messager.core.domain.InboundAttachment> attachments) {
        var tenantId = channel.tenantId();
        List<CallbackSubscription> subs = subscriptions.findByTenantId(tenantId);
        if (subs.isEmpty()) return;

        UUID eventId = UUID.randomUUID();
        String requestId = RequestMetadata.requestId();
        // The persisted event carries references, not the message text (that stays in inbound_messages).
        jdbc.update("INSERT INTO messaging_core.domain_events (id, tenant_id, event_type, payload, request_id, created_at) VALUES (?,?,?,?,?,?)",
            eventId, tenantId.value(), EVENT_TYPE, write(envelope(eventId, tenantId.value(), null, requestId, channel, contact, message, false, List.of())), requestId,
            Timestamp.from(message.receivedAt()));

        for (CallbackSubscription subscription : subs) {
            if (subscription.integrationId() != null && !integrationMayReceive(subscription)) continue;
            boolean v2 = subscription.contractVersion() >= 2;
            String payload = v2
                ? write(envelope(eventId, tenantId.value(), subscription.integrationId(), requestId, channel, contact, message, true, attachments))
                : write(legacy(channel, contact, message));
            deliveries.insertIfAbsent(CallbackDelivery.pending(subscription.id(), v2 ? EVENT_TYPE : LEGACY_TYPE, payload, eventId, requestId, retryPolicy.maxAttempts()));
        }
    }

    private boolean integrationMayReceive(CallbackSubscription subscription) {
        return integrations.findByIdForTenant(subscription.integrationId(), subscription.tenantId())
            .filter(Integration::active)
            .map(i -> i.scopes().contains("messages:receive") && i.scopes().contains("callbacks:receive"))
            .orElse(false);
    }

    static Map<String, Object> envelope(UUID eventId, UUID tenantId, UUID integrationId, String requestId, ChannelIdentity channel, Contact contact,
                                                InboundMessage message, boolean includeText,
                                                List<io.messager.core.domain.InboundAttachment> attachments) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("eventId", eventId.toString());
        body.put("eventType", EVENT_TYPE);
        body.put("tenantId", tenantId.toString());
        body.put("integrationId", integrationId == null ? null : integrationId.toString());
        body.put("requestId", requestId);
        body.put("channel", Map.of("id", channel.id().value().toString(), "type", channel.channelType().name()));
        body.put("contact", Map.of("id", contact.id().value().toString(), "externalId", contact.externalId()));
        Map<String, Object> msg = new LinkedHashMap<>();
        msg.put("id", message.id().value().toString());
        if (includeText) msg.put("text", message.content());
        // the images travel inline (base64) only in the delivered body; the persisted domain event never holds content
        if (includeText && attachments != null && !attachments.isEmpty()) {
            msg.put("attachments", attachments.stream().map(a -> Map.of(
                "filename", a.filename(), "contentType", a.contentType(), "size", a.content().length,
                "contentBase64", java.util.Base64.getEncoder().encodeToString(a.content()))).toList());
        }
        msg.put("receivedAt", message.receivedAt().toString());
        if (message.sentAt() != null) msg.put("sentAt", message.sentAt().toString());
        body.put("message", msg);
        return body;
    }

    private static Map<String, Object> legacy(ChannelIdentity channel, Contact contact, InboundMessage message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("eventType", LEGACY_TYPE);
        body.put("channelIdentityId", channel.id().value().toString());
        body.put("conversationId", message.conversationId().value().toString());
        body.put("messageId", message.id().value().toString());
        body.put("externalMessageId", message.externalMessageId());
        body.put("from", contact.externalId());
        body.put("text", message.content());
        body.put("receivedAt", message.receivedAt().toString());
        return body;
    }

    private String write(Object event) {
        try { return objectMapper.writeValueAsString(event); }
        catch (JsonProcessingException exception) { throw new IllegalStateException("failed to serialize callback payload", exception); }
    }
}
