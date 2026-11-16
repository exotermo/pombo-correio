package io.messager.core.infrastructure.persistence;

import io.messager.core.application.InboundMessageRepository;
import io.messager.core.domain.ConversationId;
import io.messager.core.domain.InboundMessage;
import io.messager.core.domain.InboundMessageId;
import java.time.Instant;
import io.messager.core.application.IntegrationRepository;
import io.messager.core.domain.TenantId;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class JdbcInboundMessageStore implements InboundMessageRepository {
    private final JdbcTemplate jdbc;

    public JdbcInboundMessageStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // On conflict against inbound_messages_conversation_external_uk, the DO UPDATE is a
    // harmless self-assignment — it exists only so RETURNING still hands back the existing
    // row in the same statement. Postgres's `xmax = 0` system column is true only for a row
    // that this exact command inserted (vs. one it found via the conflict path and merely
    // "updated" with itself), which is what lets a single round trip answer both "give me the
    // row" and "was this a fresh insert or a duplicate" atomically — no separate SELECT, so
    // two concurrent redeliveries of the same externalMessageId can never both see themselves
    // as the winner.
    @Override
    public InsertResult insertIfAbsent(InboundMessage message) {
        return jdbc.queryForObject("""
            INSERT INTO messaging_core.inbound_messages (id, conversation_id, external_message_id, content, received_at, sent_at)
            VALUES (?, ?, ?, ?, ?, ?)
            ON CONFLICT (conversation_id, external_message_id)
                DO UPDATE SET conversation_id = inbound_messages.conversation_id
            RETURNING id, conversation_id, external_message_id, content, received_at, sent_at, (xmax = 0) AS inserted
            """, (rs, rowNum) -> new InsertResult(
                new InboundMessage(new InboundMessageId(rs.getObject("id", UUID.class)),
                    new ConversationId(rs.getObject("conversation_id", UUID.class)),
                    rs.getString("external_message_id"), rs.getString("content"), rs.getTimestamp("received_at").toInstant(),
                    rs.getTimestamp("sent_at") == null ? null : rs.getTimestamp("sent_at").toInstant()),
                rs.getBoolean("inserted")),
            UUID.randomUUID(), message.conversationId().value(), message.externalMessageId(), message.content(), java.sql.Timestamp.from(Instant.now()),
            message.sentAt() == null ? null : java.sql.Timestamp.from(message.sentAt()));
    }

    @Override
    public IntegrationRepository.Paged<InboundView> search(TenantId tenantId, UUID channelId, UUID contactId, Instant since, int page, int size) {
        StringBuilder where = new StringBuilder(" WHERE c.tenant_id = ?");
        java.util.List<Object> args = new java.util.ArrayList<>(); args.add(tenantId.value());
        if (channelId != null) { where.append(" AND c.channel_identity_id = ?"); args.add(channelId); }
        if (contactId != null) { where.append(" AND c.contact_id = ?"); args.add(contactId); }
        if (since != null) { where.append(" AND m.received_at >= ?"); args.add(java.sql.Timestamp.from(since)); }
        String from = " FROM messaging_core.inbound_messages m JOIN messaging_core.conversations c ON c.id = m.conversation_id"
            + " JOIN messaging_core.channel_identities ch ON ch.id = c.channel_identity_id JOIN messaging_core.contacts ct ON ct.id = c.contact_id";
        Long total = jdbc.queryForObject("SELECT count(*)" + from + where, Long.class, args.toArray());
        args.add(size); args.add((long) page * size);
        java.util.List<InboundView> items = jdbc.query("SELECT m.id, m.conversation_id, c.channel_identity_id, ch.channel_type, c.contact_id, ct.external_id, m.external_message_id, m.content, m.received_at"
            + from + where + " ORDER BY m.received_at DESC, m.id LIMIT ? OFFSET ?",
            (rs, n) -> new InboundView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                io.messager.core.domain.ChannelType.valueOf(rs.getString(4)), rs.getObject(5, UUID.class), rs.getString(6), rs.getString(7), rs.getString(8),
                rs.getTimestamp(9).toInstant()), args.toArray());
        return new IntegrationRepository.Paged<>(items, total == null ? 0 : total);
    }
}
