package io.messager.core.infrastructure.persistence;

import io.messager.core.application.ConversationRepository;
import io.messager.core.domain.ChannelIdentityId;
import io.messager.core.domain.ContactId;
import io.messager.core.domain.Conversation;
import io.messager.core.domain.ConversationId;
import io.messager.core.domain.ConversationStatus;
import io.messager.core.domain.TenantId;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class JdbcConversationStore implements ConversationRepository {
    private final JdbcTemplate jdbc;

    public JdbcConversationStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Conversation> findById(ConversationId id) {
        return jdbc.query("SELECT id, tenant_id, channel_identity_id, contact_id, status, created_at FROM messaging_core.conversations WHERE id = ?",
            JdbcConversationStore::map, id.value()).stream().findFirst();
    }

    // Same atomic get-or-create pattern as JdbcContactStore.findOrCreate, keyed by
    // conversations_channel_contact_uk. See JdbcContactStore for why the table is
    // schema-qualified explicitly.
    @Override
    public Conversation findOrCreate(TenantId tenantId, ChannelIdentityId channelIdentityId, ContactId contactId) {
        return jdbc.queryForObject("""
            INSERT INTO messaging_core.conversations (id, tenant_id, channel_identity_id, contact_id, status, created_at)
            VALUES (?, ?, ?, ?, ?, ?)
            ON CONFLICT (channel_identity_id, contact_id)
                DO UPDATE SET channel_identity_id = conversations.channel_identity_id
            RETURNING id, tenant_id, channel_identity_id, contact_id, status, created_at
            """, JdbcConversationStore::map, UUID.randomUUID(), tenantId.value(), channelIdentityId.value(),
            contactId.value(), ConversationStatus.ACTIVE.name(), java.sql.Timestamp.from(Instant.now()));
    }

    private static Conversation map(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new Conversation(new ConversationId(rs.getObject("id", UUID.class)), new TenantId(rs.getObject("tenant_id", UUID.class)),
            new ChannelIdentityId(rs.getObject("channel_identity_id", UUID.class)), new ContactId(rs.getObject("contact_id", UUID.class)),
            ConversationStatus.valueOf(rs.getString("status")), rs.getTimestamp("created_at").toInstant());
    }
}
