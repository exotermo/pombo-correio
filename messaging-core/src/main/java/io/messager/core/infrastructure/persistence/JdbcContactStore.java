package io.messager.core.infrastructure.persistence;

import io.messager.core.application.ContactRepository;
import io.messager.core.domain.ChannelType;
import io.messager.core.domain.Contact;
import io.messager.core.domain.ContactId;
import io.messager.core.domain.TenantId;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class JdbcContactStore implements ContactRepository {
    private final JdbcTemplate jdbc;

    public JdbcContactStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Contact> findById(ContactId id) {
        return jdbc.query("SELECT id, tenant_id, channel_type, external_id, allowed, created_at FROM messaging_core.contacts WHERE id = ?",
            JdbcContactStore::map, id.value()).stream().findFirst();
    }

    @Override
    public Optional<Contact> find(TenantId tenantId, io.messager.core.domain.ChannelType channelType, String externalId) {
        return jdbc.query("""
            SELECT id, tenant_id, channel_type, external_id, allowed, created_at
              FROM messaging_core.contacts WHERE tenant_id = ? AND channel_type = ? AND external_id = ?
            """, JdbcContactStore::map, tenantId.value(), channelType.name(), externalId).stream().findFirst();
    }

    @Override
    public List<Contact> findByTenantId(TenantId tenantId) {
        return jdbc.query("""
            SELECT id, tenant_id, channel_type, external_id, allowed, created_at
              FROM messaging_core.contacts WHERE tenant_id = ? ORDER BY created_at DESC
            """, JdbcContactStore::map, tenantId.value());
    }

    // Single round trip, race-safe: on a conflict against contacts_tenant_channel_external_uk,
    // the harmless self-update still lets RETURNING hand back the row that already existed —
    // no separate SELECT, no find-then-insert window for two concurrent callers to both insert.
    // Table is schema-qualified explicitly: unlike the JPA repositories, raw JdbcTemplate SQL
    // isn't patched by spring.jpa.properties.hibernate.default_schema (that only rewrites
    // Hibernate-generated SQL), so it must not rely on the connection's default schema/search_path.
    @Override
    public Contact findOrCreate(TenantId tenantId, ChannelType channelType, String externalId) {
        return jdbc.queryForObject("""
            INSERT INTO messaging_core.contacts (id, tenant_id, channel_type, external_id, allowed, created_at)
            VALUES (?, ?, ?, ?, false, ?)
            ON CONFLICT (tenant_id, channel_type, external_id)
                DO UPDATE SET tenant_id = contacts.tenant_id
            RETURNING id, tenant_id, channel_type, external_id, allowed, created_at
            """, JdbcContactStore::map, UUID.randomUUID(), tenantId.value(), channelType.name(), externalId, java.sql.Timestamp.from(Instant.now()));
    }

    @Override
    @Transactional
    public Optional<Contact> updateAllowed(ContactId id, TenantId tenantId, boolean allowed) {
        try {
            Contact updated = jdbc.queryForObject("""
                UPDATE messaging_core.contacts SET allowed = ?
                 WHERE id = ? AND tenant_id = ?
                 RETURNING id, tenant_id, channel_type, external_id, allowed, created_at
                """, JdbcContactStore::map, allowed, id.value(), tenantId.value());
            if (allowed) jdbc.update("INSERT INTO messaging_core.contact_scopes(contact_id,scope) VALUES (?, 'AUTOMATION_INBOUND') ON CONFLICT DO NOTHING", id.value());
            return Optional.of(updated);
        } catch (EmptyResultDataAccessException exception) {
            return Optional.empty();
        }
    }

    private static Contact map(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new Contact(new ContactId(rs.getObject("id", UUID.class)), new TenantId(rs.getObject("tenant_id", UUID.class)),
            ChannelType.valueOf(rs.getString("channel_type")), rs.getString("external_id"), rs.getBoolean("allowed"),
            rs.getTimestamp("created_at").toInstant());
    }
}
