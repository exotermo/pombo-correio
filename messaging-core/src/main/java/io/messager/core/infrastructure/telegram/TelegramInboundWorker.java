package io.messager.core.infrastructure.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import io.messager.core.application.ChannelIdentityRepository;
import io.messager.core.application.ReceiveInboundMessageUseCase;
import io.messager.core.domain.ChannelStatus;
import io.messager.core.domain.ChannelType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class TelegramInboundWorker {
    private static final Logger log = LoggerFactory.getLogger(TelegramInboundWorker.class);
    private final ChannelIdentityRepository channels;
    private final TelegramAdapter adapter;
    private final ReceiveInboundMessageUseCase inbound;
    private final JdbcTemplate jdbc;
    private io.messager.core.infrastructure.metrics.WorkerHeartbeats heartbeats;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setHeartbeats(io.messager.core.infrastructure.metrics.WorkerHeartbeats heartbeats) { this.heartbeats = heartbeats; }
    public TelegramInboundWorker(ChannelIdentityRepository channels, TelegramAdapter adapter,
                                 ReceiveInboundMessageUseCase inbound, JdbcTemplate jdbc) {
        this.channels=channels; this.adapter=adapter; this.inbound=inbound; this.jdbc=jdbc;
    }
    @Scheduled(fixedDelayString="${messaging.telegram.poll-interval-ms:3000}")
    public void poll() {
        if (heartbeats != null) heartbeats.beat("telegram");
        for (var channel : channels.findByChannelType(ChannelType.TELEGRAM)) {
            if (channel.status()!=ChannelStatus.CONNECTED) continue;
            try {
                long offset=jdbc.query("SELECT next_update_id FROM messaging_core.telegram_poll_offsets WHERE channel_identity_id=?",
                    (rs,row)->rs.getLong(1),channel.id().value()).stream().findFirst().orElse(0L);
                JsonNode updates=adapter.getUpdates(channel.id(),offset);
                if (!updates.isArray()) throw new IllegalStateException("Telegram updates response is not an array");
                for (JsonNode update : updates) {
                    long updateId=update.path("update_id").asLong(-1);
                    if (updateId<offset) continue;
                    JsonNode message=update.path("message");
                    String content=message.path("text").asText("");
                    String chatType=message.path("chat").path("type").asText("");
                    if ("private".equals(chatType) && !content.isBlank() && content.length()<=16000) {
                        String chatId=message.path("chat").path("id").asText();
                        if (!chatId.isBlank()) inbound.receive(channel.id(),Long.toString(updateId),chatId,content);
                    }
                    offset=updateId+1;
                    jdbc.update("INSERT INTO messaging_core.telegram_poll_offsets(channel_identity_id,next_update_id) VALUES (?,?) ON CONFLICT (channel_identity_id) DO UPDATE SET next_update_id=GREATEST(messaging_core.telegram_poll_offsets.next_update_id,EXCLUDED.next_update_id)",channel.id().value(),offset);
                }
            } catch (RuntimeException exception) {
                log.warn("Telegram polling failed for channel {}: {} (credentials omitted)",channel.id().value(),exception.getClass().getSimpleName());
            }
        }
    }
}
