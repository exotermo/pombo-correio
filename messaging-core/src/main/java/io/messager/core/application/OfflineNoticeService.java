package io.messager.core.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.messager.core.domain.CallbackDelivery;
import io.messager.core.domain.CallbackSubscription;
import io.messager.core.domain.ChannelIdentityId;
import java.time.Duration;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * When a MESSAGE_RECEIVED callback cannot reach the consumer, answers the person on its behalf with the integration's own
 * texts (nothing configured = nothing sent):
 *  - FIRST failure of a delivery → offline text ("the system is restarting, I kept your message"), at most once per contact
 *    every 10 minutes;
 *  - delivery given up (DEAD) → dead text ("could not deliver, try again later").
 * Sent as the tenant itself through the normal outbound queue, idempotent per delivery. Never throws: a notice that fails
 * must not change the delivery's own outcome.
 */
public class OfflineNoticeService {
    public enum Kind { FIRST_FAILURE, GAVE_UP }

    static final Duration WINDOW = Duration.ofMinutes(10);
    private static final Logger log = LoggerFactory.getLogger(OfflineNoticeService.class);

    private final OfflineReplyRepository texts;
    private final SendMessageUseCase send;
    private final ObjectMapper mapper;

    public OfflineNoticeService(OfflineReplyRepository texts, SendMessageUseCase send, ObjectMapper mapper) {
        this.texts = texts; this.send = send; this.mapper = mapper;
    }

    public void notify(CallbackSubscription subscription, CallbackDelivery delivery, Kind kind) {
        try {
            if (subscription.integrationId() == null || !"MESSAGE_RECEIVED".equals(delivery.eventType())) return;
            var t = texts.find(subscription.integrationId()).orElse(null);
            if (t == null) return;
            String text = kind == Kind.FIRST_FAILURE ? t.offline() : t.dead();
            if (text == null || text.isBlank()) return;
            JsonNode body = mapper.readTree(delivery.payload());
            String channelId = body.at("/channel/id").asText("");
            String to = body.at("/contact/externalId").asText("");
            if (channelId.isBlank() || to.isBlank()) return;
            if (kind == Kind.FIRST_FAILURE && !texts.claimNotice(subscription.integrationId(), to, WINDOW)) return;
            send.sendIdempotent(subscription.tenantId(), new ChannelIdentityId(UUID.fromString(channelId)), to, text.strip(),
                "offline-notice:" + delivery.id().value() + ":" + kind.name().toLowerCase(), false);
        } catch (Exception e) {
            log.warn("offline notice for delivery {} not sent ({})", delivery.id().value(), e.getClass().getSimpleName());
        }
    }
}
