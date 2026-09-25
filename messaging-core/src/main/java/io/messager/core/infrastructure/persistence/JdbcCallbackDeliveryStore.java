package io.messager.core.infrastructure.persistence;

import io.messager.core.application.CallbackDeliveryRepository;
import io.messager.core.application.IntegrationRepository;
import io.messager.core.domain.CallbackDelivery;
import io.messager.core.domain.CallbackDeliveryId;
import io.messager.core.domain.CallbackSubscriptionId;
import io.messager.core.domain.JobStatus;
import io.messager.core.domain.TenantId;
import io.messager.core.infrastructure.web.AuditSanitizer;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

// Same claim/retry SQL patterns as JdbcOutboundJobStore (status-guarded atomic claim, sweeper-based crash
// recovery), extended with attempt history, dead-letter bookkeeping and tenant-scoped reads.
@Component
public class JdbcCallbackDeliveryStore implements CallbackDeliveryRepository {
    private static final String COLUMNS = """
        d.id, d.callback_subscription_id, d.event_type, d.payload, d.status, d.attempt, d.max_attempts, d.available_at,
        d.claimed_by, d.claimed_at, d.lease_expires_at, d.last_error, d.created_at, d.updated_at, d.version,
        d.event_id, d.request_id, d.last_status_code, d.delivered_at, d.dead_at""";
    private static final String RETURNING = """
        id, callback_subscription_id, event_type, payload, status, attempt, max_attempts, available_at,
        claimed_by, claimed_at, lease_expires_at, last_error, created_at, updated_at, version,
        event_id, request_id, last_status_code, delivered_at, dead_at""";
    private final JdbcTemplate jdbc;

    public JdbcCallbackDeliveryStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override
    public boolean insertIfAbsent(CallbackDelivery d) {
        return jdbc.update("""
            INSERT INTO messaging_core.callback_deliveries
                (id, callback_subscription_id, event_type, payload, status, attempt, max_attempts, available_at,
                 claimed_by, claimed_at, lease_expires_at, last_error, created_at, updated_at, version, event_id, request_id)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
            ON CONFLICT DO NOTHING
            """, d.id().value(), d.callbackSubscriptionId().value(), d.eventType(), d.payload(),
            d.status().name(), d.attempt(), d.maxAttempts(), Timestamp.from(d.availableAt()),
            d.claimedBy(), d.claimedAt() == null ? null : Timestamp.from(d.claimedAt()),
            d.leaseExpiresAt() == null ? null : Timestamp.from(d.leaseExpiresAt()), d.lastError(),
            Timestamp.from(d.createdAt()), Timestamp.from(d.updatedAt()), d.version(), d.eventId(), d.requestId()) > 0;
    }

    @Override
    public Optional<CallbackDelivery> findById(CallbackDeliveryId id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM messaging_core.callback_deliveries d WHERE d.id = ?", JdbcCallbackDeliveryStore::map, id.value()).stream().findFirst();
    }

    @Override
    public Optional<CallbackDelivery> findByIdForTenant(CallbackDeliveryId id, TenantId tenantId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM messaging_core.callback_deliveries d JOIN messaging_core.callback_subscriptions s ON s.id = d.callback_subscription_id WHERE d.id = ? AND s.tenant_id = ?",
            JdbcCallbackDeliveryStore::map, id.value(), tenantId.value()).stream().findFirst();
    }

    @Override
    public Optional<CallbackDelivery> claim(CallbackDeliveryId id, String workerId, Duration leaseDuration) {
        Instant now = Instant.now();
        return jdbc.query("""
            UPDATE messaging_core.callback_deliveries
               SET status = 'CLAIMED', claimed_by = ?, claimed_at = ?, lease_expires_at = ?, updated_at = ?, version = version + 1
             WHERE id = ? AND status IN ('PENDING','RETRY')
             RETURNING
""" + RETURNING, JdbcCallbackDeliveryStore::map, workerId, Timestamp.from(now), Timestamp.from(now.plus(leaseDuration)),
            Timestamp.from(now), id.value()).stream().findFirst();
    }

    @Override
    public void markRunning(CallbackDeliveryId id) {
        jdbc.update("UPDATE messaging_core.callback_deliveries SET status = 'RUNNING', updated_at = now(), version = version + 1 WHERE id = ?", id.value());
    }

    @Override
    public void markDone(CallbackDeliveryId id, int statusCode) {
        jdbc.update("UPDATE messaging_core.callback_deliveries SET status = 'DONE', attempt = attempt + 1, last_status_code = ?, last_error = NULL, delivered_at = now(), updated_at = now(), version = version + 1 WHERE id = ?", statusCode, id.value());
    }

    @Override
    public void markFailed(CallbackDeliveryId id, String message) {
        jdbc.update("UPDATE messaging_core.callback_deliveries SET status = 'FAILED', last_error = ?, updated_at = now(), version = version + 1 WHERE id = ?", AuditSanitizer.sanitize(message, 500), id.value());
    }

    @Override
    public JobStatus retryOrDead(CallbackDeliveryId id, String message, Duration delay, Integer statusCode) {
        String status = jdbc.queryForObject("""
            UPDATE messaging_core.callback_deliveries
               SET status = CASE WHEN attempt + 1 >= max_attempts THEN 'DEAD' ELSE 'RETRY' END,
                   dead_at = CASE WHEN attempt + 1 >= max_attempts THEN now() ELSE NULL END,
                   attempt = attempt + 1,
                   available_at = now() + (? * interval '1 millisecond'),
                   last_error = ?, last_status_code = ?,
                   updated_at = now(), version = version + 1
             WHERE id = ?
             RETURNING status
            """, String.class, delay.toMillis(), AuditSanitizer.sanitize(message, 500), statusCode, id.value());
        return JobStatus.valueOf(status);
    }

    @Override
    public void release(CallbackDeliveryId id) {
        jdbc.update("UPDATE messaging_core.callback_deliveries SET status = 'PENDING', claimed_by = NULL, claimed_at = NULL, lease_expires_at = NULL, updated_at = now(), version = version + 1 WHERE id = ?", id.value());
    }

    @Override
    public List<CallbackDeliveryId> listClaimable(int limit) {
        return jdbc.query("""
            SELECT d.id FROM messaging_core.callback_deliveries d
              JOIN messaging_core.callback_subscriptions s ON s.id = d.callback_subscription_id
             WHERE d.status IN ('PENDING','RETRY') AND d.available_at <= now() AND s.status = 'ACTIVE'
             ORDER BY d.created_at ASC
             LIMIT ?
            """, (rs, rowNum) -> new CallbackDeliveryId(rs.getObject("id", UUID.class)), limit);
    }

    @Override
    public List<CallbackDeliveryId> requeueOrphaned() {
        return jdbc.query("""
            UPDATE messaging_core.callback_deliveries
               SET status = CASE WHEN attempt + 1 >= max_attempts THEN 'DEAD' ELSE 'RETRY' END,
                   dead_at = CASE WHEN attempt + 1 >= max_attempts THEN now() ELSE NULL END,
                   attempt = attempt + 1,
                   available_at = now() + interval '30 seconds',
                   last_error = 'lease expired, requeued by sweeper',
                   updated_at = now(),
                   version = version + 1
             WHERE status IN ('CLAIMED','RUNNING') AND lease_expires_at < now()
             RETURNING id, status
            """, (rs, rowNum) -> "RETRY".equals(rs.getString("status")) ? new CallbackDeliveryId(rs.getObject("id", UUID.class)) : null)
            .stream().filter(java.util.Objects::nonNull).toList();
    }

    @Override
    public void recordAttempt(Attempt a) {
        jdbc.update("INSERT INTO messaging_core.callback_delivery_attempts (id, delivery_id, attempt_no, started_at, duration_ms, outcome, http_status, error, request_id) VALUES (?,?,?,?,?,?,?,?,?)",
            a.id(), a.deliveryId(), a.attemptNo(), Timestamp.from(a.startedAt()), (int) Math.min(a.durationMs(), Integer.MAX_VALUE), a.outcome(), a.httpStatus(),
            AuditSanitizer.sanitize(a.error(), 500), a.requestId());
    }

    @Override
    public List<Attempt> attempts(CallbackDeliveryId id) {
        return jdbc.query("SELECT id, delivery_id, attempt_no, started_at, duration_ms, outcome, http_status, error, request_id FROM messaging_core.callback_delivery_attempts WHERE delivery_id = ? ORDER BY attempt_no, started_at",
            (rs, n) -> new Attempt(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getInt(3), rs.getTimestamp(4).toInstant(), rs.getInt(5),
                rs.getString(6), (Integer) rs.getObject(7), rs.getString(8), rs.getString(9)), id.value());
    }

    @Override
    public int requeueDead(CallbackSubscriptionId subscriptionId, UUID deliveryId) {
        String extra = deliveryId == null ? "" : " AND id = ?";
        Object[] args = deliveryId == null ? new Object[] {subscriptionId.value()} : new Object[] {subscriptionId.value(), deliveryId};
        return jdbc.update("UPDATE messaging_core.callback_deliveries SET status = 'PENDING', attempt = 0, available_at = now(), dead_at = NULL, last_error = NULL, claimed_by = NULL, lease_expires_at = NULL, updated_at = now(), version = version + 1 WHERE callback_subscription_id = ? AND status IN ('DEAD','FAILED')" + extra, args);
    }

    @Override
    public IntegrationRepository.Paged<CallbackDelivery> search(TenantId tenantId, CallbackSubscriptionId subscriptionId, String status, int page, int size) {
        StringBuilder where = new StringBuilder(" WHERE s.tenant_id = ?");
        List<Object> args = new ArrayList<>(); args.add(tenantId.value());
        if (subscriptionId != null) { where.append(" AND d.callback_subscription_id = ?"); args.add(subscriptionId.value()); }
        if (status != null) { where.append(" AND d.status = ?"); args.add(status); }
        String from = " FROM messaging_core.callback_deliveries d JOIN messaging_core.callback_subscriptions s ON s.id = d.callback_subscription_id";
        Long total = jdbc.queryForObject("SELECT count(*)" + from + where, Long.class, args.toArray());
        args.add(size); args.add((long) page * size);
        List<CallbackDelivery> items = jdbc.query("SELECT " + COLUMNS + from + where + " ORDER BY d.created_at DESC, d.id LIMIT ? OFFSET ?", JdbcCallbackDeliveryStore::map, args.toArray());
        return new IntegrationRepository.Paged<>(items, total == null ? 0 : total);
    }

    @Override
    public Map<UUID, Stats> stats(List<UUID> subscriptionIds) {
        if (subscriptionIds.isEmpty()) return Map.of();
        String marks = String.join(",", java.util.Collections.nCopies(subscriptionIds.size(), "?"));
        Map<UUID, Stats> out = new HashMap<>();
        jdbc.query("""
            SELECT callback_subscription_id,
                   count(*) FILTER (WHERE status IN ('PENDING','RETRY','CLAIMED','RUNNING')) AS pending,
                   count(*) FILTER (WHERE status IN ('DEAD','FAILED')) AS dead,
                   count(*) FILTER (WHERE status = 'DONE') AS done,
                   max(delivered_at) AS last_delivered,
                   max(updated_at) FILTER (WHERE status IN ('DEAD','FAILED','RETRY')) AS last_failure
              FROM messaging_core.callback_deliveries WHERE callback_subscription_id IN (""" + marks + ") GROUP BY callback_subscription_id",
            rs -> {
                Timestamp delivered = rs.getTimestamp("last_delivered"), failure = rs.getTimestamp("last_failure");
                out.put(rs.getObject(1, UUID.class), new Stats(rs.getLong("pending"), rs.getLong("dead"), rs.getLong("done"),
                    delivered == null ? null : delivered.toInstant(), failure == null ? null : failure.toInstant()));
            }, subscriptionIds.toArray());
        return out;
    }

    @Override
    public long countPending() {
        Long count = jdbc.queryForObject("SELECT count(*) FROM messaging_core.callback_deliveries WHERE status IN ('PENDING','RETRY')", Long.class);
        return count == null ? 0 : count;
    }

    @Override
    public Instant oldestPendingAvailableAt() {
        Timestamp ts = jdbc.queryForObject("SELECT min(available_at) FROM messaging_core.callback_deliveries WHERE status IN ('PENDING','RETRY')", Timestamp.class);
        return ts == null ? null : ts.toInstant();
    }

    private static CallbackDelivery map(ResultSet rs, int rowNum) throws SQLException {
        Timestamp claimedAt = rs.getTimestamp("claimed_at"), leaseExpiresAt = rs.getTimestamp("lease_expires_at"), delivered = rs.getTimestamp("delivered_at"), dead = rs.getTimestamp("dead_at");
        return new CallbackDelivery(new CallbackDeliveryId(rs.getObject("id", UUID.class)),
            new CallbackSubscriptionId(rs.getObject("callback_subscription_id", UUID.class)),
            rs.getString("event_type"), rs.getString("payload"), JobStatus.valueOf(rs.getString("status")),
            rs.getInt("attempt"), rs.getInt("max_attempts"), rs.getTimestamp("available_at").toInstant(),
            rs.getString("claimed_by"), claimedAt == null ? null : claimedAt.toInstant(),
            leaseExpiresAt == null ? null : leaseExpiresAt.toInstant(), rs.getString("last_error"),
            rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant(), rs.getLong("version"),
            rs.getObject("event_id", UUID.class), rs.getString("request_id"), (Integer) rs.getObject("last_status_code"),
            delivered == null ? null : delivered.toInstant(), dead == null ? null : dead.toInstant());
    }
}
