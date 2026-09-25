package io.messager.core.infrastructure.persistence;

import io.messager.core.application.OutboundMessageRepository;
import io.messager.core.domain.ConversationId;
import io.messager.core.domain.ChannelIdentityId;
import io.messager.core.domain.TenantId;
import io.messager.core.domain.OutboundMessage;
import io.messager.core.domain.OutboundMessageId;
import io.messager.core.domain.OutboundStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import io.messager.core.infrastructure.web.RequestMetadata;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class JdbcOutboundMessageStore implements OutboundMessageRepository {
    private final JdbcTemplate jdbc;

    public JdbcOutboundMessageStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public OutboundMessage insert(OutboundMessage message) {
        jdbc.update("""
            INSERT INTO messaging_core.outbound_messages
                (id, conversation_id, content, status, external_message_id, client_message_id, created_at, sent_at, version, tenant_id, integration_id)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, (SELECT tenant_id FROM messaging_core.conversations WHERE id = ?), ?)
            """, message.id().value(), message.conversationId().value(), message.content(), message.status().name(),
            message.externalMessageId(), message.clientMessageId(), Timestamp.from(message.createdAt()),
            message.sentAt() == null ? null : Timestamp.from(message.sentAt()), message.version(), message.conversationId().value(),
            RequestMetadata.current().map(RequestMetadata.Snapshot::integrationId).map(UUID::fromString).orElse(null));
        return message;
    }

    @Override
    public Optional<OutboundMessage> findByClientMessageId(TenantId tenantId, String clientMessageId) {
        return jdbc.query("""
            SELECT id, conversation_id, content, status, external_message_id, client_message_id, created_at, sent_at, version
              FROM messaging_core.outbound_messages WHERE tenant_id = ? AND client_message_id = ?
            """, JdbcOutboundMessageStore::map, tenantId.value(), clientMessageId).stream().findFirst();
    }

    @Override
    public int countRecentByConversation(ConversationId conversationId, Duration window) {
        Integer count = jdbc.queryForObject("""
            SELECT count(*) FROM messaging_core.outbound_messages
             WHERE conversation_id = ? AND created_at >= ?
            """, Integer.class, conversationId.value(), Timestamp.from(Instant.now().minus(window)));
        return count == null ? 0 : count;
    }

    @Override
    public int countRecentByChannel(ChannelIdentityId channelId, Duration window) {
        Integer count=jdbc.queryForObject("""
            SELECT count(*) FROM messaging_core.outbound_messages m
            JOIN messaging_core.conversations c ON c.id=m.conversation_id
            WHERE c.channel_identity_id=? AND m.created_at>=?
            """,Integer.class,channelId.value(),Timestamp.from(Instant.now().minus(window)));
        return count==null ? 0 : count;
    }

    @Override
    public Optional<OutboundMessage> findById(OutboundMessageId id) {
        return jdbc.query("""
            SELECT id, conversation_id, content, status, external_message_id, client_message_id, created_at, sent_at, version
              FROM messaging_core.outbound_messages WHERE id = ?
            """, JdbcOutboundMessageStore::map, id.value()).stream().findFirst();
    }

    @Override
    public Optional<OutboundMessage> findByIdForTenant(OutboundMessageId id,TenantId tenantId) {
        return jdbc.query("""
            SELECT m.id,m.conversation_id,m.content,m.status,m.external_message_id,m.client_message_id,m.created_at,m.sent_at,m.version
            FROM messaging_core.outbound_messages m
            JOIN messaging_core.conversations c ON c.id=m.conversation_id
            WHERE m.id=? AND c.tenant_id=?
            """,JdbcOutboundMessageStore::map,id.value(),tenantId.value()).stream().findFirst();
    }

    @Override
    public OutboundMessage update(OutboundMessage message) {
        try {
            long newVersion = jdbc.queryForObject("""
                UPDATE messaging_core.outbound_messages
                   SET content = ?, status = ?, external_message_id = ?, sent_at = ?, version = version + 1
                 WHERE id = ? AND version = ?
                 RETURNING version
                """, Long.class, message.content(), message.status().name(), message.externalMessageId(),
                message.sentAt() == null ? null : Timestamp.from(message.sentAt()), message.id().value(), message.version());
            return message.withVersion(newVersion);
        } catch (EmptyResultDataAccessException exception) {
            throw new OptimisticLockException();
        }
    }

    private static OutboundMessage map(ResultSet rs, int rowNum) throws SQLException {
        Timestamp sentAt = rs.getTimestamp("sent_at");
        return new OutboundMessage(new OutboundMessageId(rs.getObject("id", UUID.class)),
            new ConversationId(rs.getObject("conversation_id", UUID.class)), rs.getString("content"),
            OutboundStatus.valueOf(rs.getString("status")), rs.getString("external_message_id"), rs.getString("client_message_id"),
            rs.getTimestamp("created_at").toInstant(), sentAt == null ? null : sentAt.toInstant(), rs.getLong("version"));
    }
}
