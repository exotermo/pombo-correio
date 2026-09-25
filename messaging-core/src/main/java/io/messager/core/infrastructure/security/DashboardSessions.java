package io.messager.core.infrastructure.security;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Server-side record of human dashboard sessions. Access tokens carry the session id (sid); every request validates
 * it (through a short cache, so a revoked session stops working within seconds) against the session, the user's status
 * and the user's current role. All queries are tenant-scoped where an actor supplies them.
 */
@Component
public class DashboardSessions {
    static final Duration SESSION_TTL = Duration.ofDays(7);
    private static final long CACHE_NANOS = Duration.ofSeconds(5).toNanos();

    public record Snapshot(boolean valid, String role) { }
    public record View(UUID id, UUID userId, String email, Instant createdAt, Instant lastSeenAt, Instant expiresAt, Instant revokedAt, String ip, String userAgent) { }
    private record Cached(Snapshot snapshot, long atNanos) { }

    private final JdbcTemplate jdbc;
    private final ConcurrentHashMap<UUID, Cached> cache = new ConcurrentHashMap<>();

    public DashboardSessions(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** @return true when this ip was already used by a previous session of the user (no "new login" notice needed). */
    public boolean seenBefore(UUID userId, String ip) {
        if (ip == null) return true;
        Boolean seen = jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM messaging_core.dashboard_sessions WHERE user_id=? AND ip_address=?)", Boolean.class, userId, ip);
        return Boolean.TRUE.equals(seen);
    }

    public boolean hasAny(UUID userId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM messaging_core.dashboard_sessions WHERE user_id=?)", Boolean.class, userId));
    }

    public UUID create(UUID userId, UUID tenantId, String ip, String userAgent) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO messaging_core.dashboard_sessions(id,user_id,tenant_id,expires_at,ip_address,user_agent) VALUES (?,?,?,?,?,?)",
            id, userId, tenantId, Timestamp.from(Instant.now().plus(SESSION_TTL)), ip, truncate(userAgent, 200));
        jdbc.update("UPDATE messaging_core.dashboard_users SET last_login_at=now() WHERE id=?", userId);
        return id;
    }

    public void touch(UUID sessionId) {
        jdbc.update("UPDATE messaging_core.dashboard_sessions SET last_seen_at=now() WHERE id=?", sessionId);
    }

    /** Cached validity check used on every authenticated request. */
    public Snapshot snapshot(UUID sessionId) {
        long now = System.nanoTime();
        Cached cached = cache.get(sessionId);
        if (cached != null && now - cached.atNanos() < CACHE_NANOS) return cached.snapshot();
        List<Snapshot> rows = jdbc.query("""
            SELECT (s.revoked_at IS NULL AND s.expires_at > now() AND u.status = 'ACTIVE') AS ok, u.role
              FROM messaging_core.dashboard_sessions s JOIN messaging_core.dashboard_users u ON u.id = s.user_id WHERE s.id = ?
            """, (rs, n) -> new Snapshot(rs.getBoolean(1), rs.getString(2)), sessionId);
        Snapshot snapshot = rows.isEmpty() ? new Snapshot(false, null) : rows.getFirst();
        if (cache.size() > 10_000) cache.clear();
        cache.put(sessionId, new Cached(snapshot, now));
        return snapshot;
    }

    public boolean isActive(UUID sessionId) { return jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM messaging_core.dashboard_sessions WHERE id=? AND revoked_at IS NULL AND expires_at>now())", Boolean.class, sessionId); }

    public void revoke(UUID sessionId, String reason) {
        jdbc.update("UPDATE messaging_core.dashboard_sessions SET revoked_at=now(), revoked_reason=? WHERE id=? AND revoked_at IS NULL", reason, sessionId);
        cache.remove(sessionId);
    }

    public int revokeForUser(UUID userId, String reason) {
        int count = jdbc.update("UPDATE messaging_core.dashboard_sessions SET revoked_at=now(), revoked_reason=? WHERE user_id=? AND revoked_at IS NULL", reason, userId);
        cache.clear();
        return count;
    }

    /** Tenant-wide (optionally one user) revocation, optionally sparing the caller's current session. */
    public int revokeForTenant(UUID tenantId, UUID userId, UUID keepSession, String reason) {
        List<Object> args = new ArrayList<>(List.of(reason, tenantId));
        String sql = "UPDATE messaging_core.dashboard_sessions SET revoked_at=now(), revoked_reason=? WHERE tenant_id=? AND revoked_at IS NULL";
        if (userId != null) { sql += " AND user_id=?"; args.add(userId); }
        if (keepSession != null) { sql += " AND id<>?"; args.add(keepSession); }
        int count = jdbc.update(sql, args.toArray());
        cache.clear();
        return count;
    }

    public boolean revokeForTenantById(UUID tenantId, UUID sessionId, String reason) {
        int count = jdbc.update("UPDATE messaging_core.dashboard_sessions SET revoked_at=now(), revoked_reason=? WHERE id=? AND tenant_id=? AND revoked_at IS NULL", reason, sessionId, tenantId);
        cache.remove(sessionId);
        return count > 0;
    }

    public io.messager.core.application.IntegrationRepository.Paged<View> list(UUID tenantId, UUID userId, boolean includeInactive, int page, int size) {
        StringBuilder where = new StringBuilder(" WHERE s.tenant_id = ?");
        List<Object> args = new ArrayList<>(); args.add(tenantId);
        if (userId != null) { where.append(" AND s.user_id = ?"); args.add(userId); }
        if (!includeInactive) where.append(" AND s.revoked_at IS NULL AND s.expires_at > now()");
        String from = " FROM messaging_core.dashboard_sessions s JOIN messaging_core.dashboard_users u ON u.id = s.user_id";
        Long total = jdbc.queryForObject("SELECT count(*)" + from + where, Long.class, args.toArray());
        args.add(size); args.add((long) page * size);
        List<View> items = jdbc.query("SELECT s.id, s.user_id, u.email, s.created_at, s.last_seen_at, s.expires_at, s.revoked_at, s.ip_address, s.user_agent" + from + where
            + " ORDER BY s.last_seen_at DESC, s.id LIMIT ? OFFSET ?", (rs, n) -> {
                Timestamp revoked = rs.getTimestamp(7);
                return new View(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getTimestamp(4).toInstant(), rs.getTimestamp(5).toInstant(),
                    rs.getTimestamp(6).toInstant(), revoked == null ? null : revoked.toInstant(), rs.getString(8), rs.getString(9));
            }, args.toArray());
        return new io.messager.core.application.IntegrationRepository.Paged<>(items, total == null ? 0 : total);
    }

    public Optional<UUID> sessionOfRefreshToken(byte[] tokenHash) {
        return jdbc.query("SELECT session_id FROM messaging_core.dashboard_auth_tokens WHERE token_hash=? AND purpose='REFRESH'", (rs, n) -> rs.getObject(1, UUID.class), tokenHash).stream().filter(java.util.Objects::nonNull).findFirst();
    }

    private static String truncate(String value, int max) { return value == null ? null : value.length() <= max ? value : value.substring(0, max); }
}
