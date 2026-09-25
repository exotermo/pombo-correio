package io.messager.core.infrastructure.persistence;

import io.messager.core.application.AuditEventRepository;
import io.messager.core.domain.AuditEvent;
import io.messager.core.domain.TenantId;
import io.messager.core.infrastructure.web.AuditSanitizer;
import io.messager.core.infrastructure.web.RequestMetadata;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class JdbcAuditEventStore implements AuditEventRepository {
    private static final String COLUMNS = "id, tenant_id, action, resource_type, resource_id, actor_id, details, created_at, integration_id, result, request_id, ip_address, error";
    private final JdbcTemplate jdbc;

    public JdbcAuditEventStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override
    public void append(AuditEvent event) {
        var request = RequestMetadata.current();
        String requestId = event.requestId() != null ? event.requestId() : request.map(RequestMetadata.Snapshot::requestId).orElse(null);
        String ip = event.ip() != null ? event.ip() : request.map(RequestMetadata.Snapshot::ip).orElse(null);
        String integration = event.integrationId() != null ? event.integrationId() : request.map(RequestMetadata.Snapshot::integrationId).orElse(null);
        jdbc.update("""
            INSERT INTO messaging_core.audit_events
                (id, tenant_id, action, resource_type, resource_id, actor_id, details, created_at,
                 integration_id, result, request_id, ip_address, error)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)
            """, event.id(), event.tenantId().value(), event.action(), event.resourceType(), event.resourceId(),
            event.actorId(), AuditSanitizer.sanitize(event.details(), 1000), Timestamp.from(event.createdAt()),
            integration == null ? null : UUID.fromString(integration), event.result(), requestId, ip,
            AuditSanitizer.sanitize(event.error(), 500));
    }

    @Override
    public List<AuditEvent> findByTenantId(TenantId tenantId, int limit) {
        int bounded = Math.max(1, Math.min(limit, 250));
        return jdbc.query("SELECT " + COLUMNS + " FROM messaging_core.audit_events WHERE tenant_id = ? ORDER BY created_at DESC LIMIT ?",
            JdbcAuditEventStore::map, tenantId.value(), bounded);
    }

    @Override
    public Page search(TenantId tenantId, Filter f, int page, int size) {
        StringBuilder where = new StringBuilder(" WHERE tenant_id = ?");
        List<Object> args = new ArrayList<>(); args.add(tenantId.value());
        if (f.from() != null) { where.append(" AND created_at >= ?"); args.add(Timestamp.from(f.from())); }
        if (f.to() != null) { where.append(" AND created_at < ?"); args.add(Timestamp.from(f.to())); }
        if (f.action() != null) { where.append(" AND action = ?"); args.add(f.action()); }
        if (f.actor() != null) { where.append(" AND actor_id = ?"); args.add(f.actor()); }
        if (f.integrationId() != null) { where.append(" AND integration_id = ?"); args.add(UUID.fromString(f.integrationId())); }
        if (f.resourceType() != null) { where.append(" AND resource_type = ?"); args.add(f.resourceType()); }
        if (f.resourceId() != null) { where.append(" AND resource_id = ?"); args.add(f.resourceId()); }
        if (f.result() != null) { where.append(" AND result = ?"); args.add(f.result()); }
        if (f.requestId() != null) { where.append(" AND request_id = ?"); args.add(f.requestId()); }
        if (f.text() != null) {
            where.append(" AND (action ILIKE ? OR details ILIKE ? OR resource_id ILIKE ? OR actor_id ILIKE ?)");
            String like = "%" + f.text().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            for (int i = 0; i < 4; i++) args.add(like);
        }
        Long total = jdbc.queryForObject("SELECT count(*) FROM messaging_core.audit_events" + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args); pageArgs.add(size); pageArgs.add((long) page * size);
        List<AuditEvent> items = jdbc.query("SELECT " + COLUMNS + " FROM messaging_core.audit_events" + where
            + " ORDER BY created_at DESC, id LIMIT ? OFFSET ?", JdbcAuditEventStore::map, pageArgs.toArray());
        return new Page(items, total == null ? 0 : total);
    }

    private static AuditEvent map(ResultSet rs, int row) throws SQLException {
        UUID integration = rs.getObject("integration_id", UUID.class);
        return new AuditEvent(rs.getObject("id", UUID.class), new TenantId(rs.getObject("tenant_id", UUID.class)),
            rs.getString("action"), rs.getString("resource_type"), rs.getString("resource_id"), rs.getString("actor_id"),
            rs.getString("details"), rs.getTimestamp("created_at").toInstant(), integration == null ? null : integration.toString(),
            rs.getString("result"), rs.getString("request_id"), rs.getString("ip_address"), rs.getString("error"));
    }
}
