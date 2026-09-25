package io.messager.core.infrastructure.security;

import io.messager.core.application.ApiProblem;
import io.messager.core.application.AuditEventRepository;
import io.messager.core.application.IntegrationRepository;
import io.messager.core.domain.AuditEvent;
import io.messager.core.domain.TenantId;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Tenant-scoped management of human dashboard users. OWNER can manage everyone; ADMIN can only grant and manage the
 * operational roles (OPERATOR, VIEWER, BILLING). Nobody can act on themselves, and a tenant always keeps at least one
 * active OWNER. Every change revokes the affected user's sessions and writes an audit event.
 */
@Service
public class DashboardUserService {
    private static final Set<DashboardRole> ADMIN_MANAGEABLE = Set.of(DashboardRole.OPERATOR, DashboardRole.VIEWER, DashboardRole.BILLING);
    private final JdbcTemplate jdbc;
    private final DashboardAuthService auth;
    private final DashboardSessions sessions;
    private final AuditEventRepository audit;

    public DashboardUserService(JdbcTemplate jdbc, DashboardAuthService auth, DashboardSessions sessions, AuditEventRepository audit) {
        this.jdbc = jdbc; this.auth = auth; this.sessions = sessions; this.audit = audit;
    }

    public record UserView(UUID id, String email, String role, String status, boolean mfaEnabled, Instant lastLoginAt, Instant createdAt) { }
    public record Actor(UUID userId, UUID tenantId, DashboardRole role, UUID sessionId) { }

    public IntegrationRepository.Paged<UserView> list(UUID tenantId, String role, String status, String text, String sortColumn, boolean ascending, int page, int size) {
        StringBuilder where = new StringBuilder(" WHERE tenant_id = ?");
        List<Object> args = new ArrayList<>(); args.add(tenantId);
        if (role != null) { where.append(" AND role = ?"); args.add(role); }
        if (status != null) { where.append(" AND status = ?"); args.add(status); }
        if (text != null) { where.append(" AND email ILIKE ?"); args.add("%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"); }
        Long total = jdbc.queryForObject("SELECT count(*) FROM messaging_core.dashboard_users" + where, Long.class, args.toArray());
        args.add(size); args.add((long) page * size);
        List<UserView> items = jdbc.query("SELECT id, email, role, status, totp_enabled, last_login_at, created_at FROM messaging_core.dashboard_users" + where
            + " ORDER BY " + sortColumn + (ascending ? " ASC" : " DESC") + ", id LIMIT ? OFFSET ?", DashboardUserService::map, args.toArray());
        return new IntegrationRepository.Paged<>(items, total == null ? 0 : total);
    }

    @Transactional
    public void invite(Actor actor, String email, String role) {
        DashboardRole target = DashboardRole.parse(role).orElseThrow(() -> new IllegalArgumentException("invalid role"));
        assertCanGrant(actor, target);
        auth.invite(actor.tenantId(), email, target.name(), actor.userId().toString());
    }

    @Transactional
    public UserView changeRole(Actor actor, UUID id, String role) {
        DashboardRole next = DashboardRole.parse(role).orElseThrow(() -> new IllegalArgumentException("invalid role"));
        UserView user = load(actor, id);
        assertNotSelf(actor, id);
        assertCanManage(actor, DashboardRole.parse(user.role()).orElseThrow());
        assertCanGrant(actor, next);
        if (user.role().equals(DashboardRole.OWNER.name()) && next != DashboardRole.OWNER) assertNotLastOwner(actor.tenantId(), id);
        jdbc.update("UPDATE messaging_core.dashboard_users SET role=?, updated_at=now() WHERE id=? AND tenant_id=?", next.name(), id, actor.tenantId());
        sessions.revokeForUser(id, "ROLE_CHANGED");
        record(actor, "USER_ROLE_CHANGED", id, "Role changed from " + user.role() + " to " + next);
        return load(actor, id);
    }

    @Transactional
    public UserView setEnabled(Actor actor, UUID id, boolean enabled) {
        UserView user = load(actor, id);
        assertNotSelf(actor, id);
        assertCanManage(actor, DashboardRole.parse(user.role()).orElseThrow());
        if (enabled) {
            // A user that never activated its invitation stays INVITED; only DISABLED users can be re-enabled.
            if (!"DISABLED".equals(user.status())) throw new ApiProblem(HttpStatus.CONFLICT, "conflict", "user is not disabled");
            jdbc.update("UPDATE messaging_core.dashboard_users SET status='ACTIVE', failed_logins=0, locked_until=NULL, updated_at=now() WHERE id=? AND tenant_id=?", id, actor.tenantId());
        } else {
            if ("DISABLED".equals(user.status())) throw new ApiProblem(HttpStatus.CONFLICT, "conflict", "user is already disabled");
            if (user.role().equals(DashboardRole.OWNER.name())) assertNotLastOwner(actor.tenantId(), id);
            jdbc.update("UPDATE messaging_core.dashboard_users SET status='DISABLED', updated_at=now() WHERE id=? AND tenant_id=?", id, actor.tenantId());
            sessions.revokeForUser(id, "USER_DISABLED");
        }
        record(actor, enabled ? "USER_ENABLED" : "USER_DISABLED", id, "User " + (enabled ? "enabled" : "disabled"));
        return load(actor, id);
    }

    @Transactional
    public void delete(Actor actor, UUID id) {
        UserView user = load(actor, id);
        assertNotSelf(actor, id);
        assertCanManage(actor, DashboardRole.parse(user.role()).orElseThrow());
        if (user.role().equals(DashboardRole.OWNER.name())) assertNotLastOwner(actor.tenantId(), id);
        sessions.revokeForUser(id, "USER_DELETED");
        jdbc.update("DELETE FROM messaging_core.dashboard_users WHERE id=? AND tenant_id=?", id, actor.tenantId());
        record(actor, "USER_DELETED", id, "User " + user.email() + " removed");
    }

    @Transactional
    public int revokeSessions(Actor actor, UUID userId, boolean keepCurrent) {
        if (userId != null) load(actor, userId); // must belong to the actor's tenant
        int revoked = sessions.revokeForTenant(actor.tenantId(), userId, keepCurrent ? actor.sessionId() : null, "REVOKED_BY_ADMIN");
        audit.append(AuditEvent.of(new TenantId(actor.tenantId()), "SESSIONS_REVOKED", "SESSION", userId == null ? "*" : userId.toString(), actor.userId().toString(),
            revoked + " session(s) revoked" + (userId == null ? " tenant-wide" : "")));
        return revoked;
    }

    @Transactional
    public void revokeSession(Actor actor, UUID sessionId) {
        if (!sessions.revokeForTenantById(actor.tenantId(), sessionId, "REVOKED_BY_ADMIN")) throw new NoSuchElementException("session not found");
        audit.append(AuditEvent.of(new TenantId(actor.tenantId()), "SESSIONS_REVOKED", "SESSION", sessionId.toString(), actor.userId().toString(), "1 session revoked"));
    }

    private UserView load(Actor actor, UUID id) {
        return jdbc.query("SELECT id, email, role, status, totp_enabled, last_login_at, created_at FROM messaging_core.dashboard_users WHERE id=? AND tenant_id=?",
            DashboardUserService::map, id, actor.tenantId()).stream().findFirst().orElseThrow(() -> new NoSuchElementException("user not found"));
    }

    private void assertCanGrant(Actor actor, DashboardRole target) {
        if (actor.role() == DashboardRole.OWNER) return;
        if (actor.role() == DashboardRole.ADMIN && ADMIN_MANAGEABLE.contains(target)) return;
        throw new ApiProblem(HttpStatus.FORBIDDEN, "forbidden", "operation is not allowed");
    }

    private void assertCanManage(Actor actor, DashboardRole targetCurrent) {
        if (actor.role() == DashboardRole.OWNER) return;
        if (actor.role() == DashboardRole.ADMIN && ADMIN_MANAGEABLE.contains(targetCurrent)) return;
        throw new ApiProblem(HttpStatus.FORBIDDEN, "forbidden", "operation is not allowed");
    }

    private static void assertNotSelf(Actor actor, UUID id) {
        if (actor.userId().equals(id)) throw new ApiProblem(HttpStatus.CONFLICT, "cannot_modify_self", "you cannot change your own role, status or account");
    }

    private void assertNotLastOwner(UUID tenantId, UUID excluding) {
        Integer others = jdbc.queryForObject("SELECT count(*) FROM messaging_core.dashboard_users WHERE tenant_id=? AND role='OWNER' AND status IN ('ACTIVE','INVITED') AND id<>?", Integer.class, tenantId, excluding);
        if (others == null || others == 0) throw new ApiProblem(HttpStatus.CONFLICT, "last_owner", "a tenant must keep at least one active owner");
    }

    private void record(Actor actor, String action, UUID target, String details) {
        audit.append(AuditEvent.of(new TenantId(actor.tenantId()), action, "USER", target.toString(), actor.userId().toString(), details));
    }

    private static UserView map(ResultSet rs, int row) throws SQLException {
        Timestamp last = rs.getTimestamp("last_login_at");
        return new UserView(rs.getObject("id", UUID.class), rs.getString("email"), rs.getString("role"), rs.getString("status"), rs.getBoolean("totp_enabled"),
            last == null ? null : last.toInstant(), rs.getTimestamp("created_at").toInstant());
    }

    static String lower(String value) { return value == null ? null : value.toLowerCase(Locale.ROOT); }
}
