package io.messager.core.infrastructure.persistence;

import io.messager.core.application.CallbackSubscriptionRepository;
import io.messager.core.application.IntegrationRepository;
import io.messager.core.domain.CallbackSubscription;
import io.messager.core.domain.CallbackSubscriptionId;
import io.messager.core.domain.TenantId;
import io.messager.core.infrastructure.security.ChannelCredentialCipher;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Secrets are AES-GCM encrypted at rest when the credential key is configured; plaintext only as a dev fallback. */
@Component
public class JdbcCallbackSubscriptionStore implements CallbackSubscriptionRepository {
    private static final String COLUMNS = "id, tenant_id, url, secret, secret_encrypted, created_at, integration_id, description, status, contract_version, consecutive_failures, paused_reason, paused_at, updated_at";
    private final JdbcTemplate jdbc;
    private final ChannelCredentialCipher cipher;

    public JdbcCallbackSubscriptionStore(JdbcTemplate jdbc, ChannelCredentialCipher cipher) { this.jdbc = jdbc; this.cipher = cipher; }

    @Override
    public CallbackSubscription save(CallbackSubscription s) {
        boolean encrypt = cipher.configured();
        jdbc.update("""
            INSERT INTO messaging_core.callback_subscriptions
                (id, tenant_id, url, secret, secret_encrypted, created_at, integration_id, description, status, contract_version, updated_at)
            VALUES (?,?,?,?,?,?,?,?,?,?,?)
            """, s.id().value(), s.tenantId().value(), s.url(), encrypt ? null : s.secret(), encrypt ? cipher.encrypt(s.secret()) : null,
            Timestamp.from(s.createdAt()), s.integrationId(), s.description(), s.status().name(), s.contractVersion(), Timestamp.from(s.updatedAt()));
        return s;
    }

    @Override
    public Optional<CallbackSubscription> findById(CallbackSubscriptionId id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM messaging_core.callback_subscriptions WHERE id = ?", this::map, id.value()).stream().findFirst();
    }

    @Override
    public Optional<CallbackSubscription> findByIdForTenant(CallbackSubscriptionId id, TenantId tenantId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM messaging_core.callback_subscriptions WHERE id = ? AND tenant_id = ?", this::map, id.value(), tenantId.value()).stream().findFirst();
    }

    @Override
    public List<CallbackSubscription> findByTenantId(TenantId tenantId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM messaging_core.callback_subscriptions WHERE tenant_id = ? ORDER BY created_at", this::map, tenantId.value());
    }

    @Override
    public IntegrationRepository.Paged<CallbackSubscription> search(TenantId tenantId, String status, UUID integrationId, int page, int size) {
        StringBuilder where = new StringBuilder(" WHERE tenant_id = ?");
        List<Object> args = new ArrayList<>(); args.add(tenantId.value());
        if (status != null) { where.append(" AND status = ?"); args.add(status); }
        if (integrationId != null) { where.append(" AND integration_id = ?"); args.add(integrationId); }
        Long total = jdbc.queryForObject("SELECT count(*) FROM messaging_core.callback_subscriptions" + where, Long.class, args.toArray());
        args.add(size); args.add((long) page * size);
        List<CallbackSubscription> items = jdbc.query("SELECT " + COLUMNS + " FROM messaging_core.callback_subscriptions" + where + " ORDER BY created_at DESC, id LIMIT ? OFFSET ?", this::map, args.toArray());
        return new IntegrationRepository.Paged<>(items, total == null ? 0 : total);
    }

    @Override
    public void update(TenantId tenantId, CallbackSubscriptionId id, String url, String description, int contractVersion) {
        jdbc.update("UPDATE messaging_core.callback_subscriptions SET url=?, description=?, contract_version=?, updated_at=now() WHERE id=? AND tenant_id=?",
            url, description, contractVersion, id.value(), tenantId.value());
    }

    @Override
    public void replaceSecret(TenantId tenantId, CallbackSubscriptionId id, String secret) {
        boolean encrypt = cipher.configured();
        jdbc.update("UPDATE messaging_core.callback_subscriptions SET secret=?, secret_encrypted=?, updated_at=now() WHERE id=? AND tenant_id=?",
            encrypt ? null : secret, encrypt ? cipher.encrypt(secret) : null, id.value(), tenantId.value());
    }

    @Override
    public void pause(CallbackSubscriptionId id, String reason) {
        jdbc.update("UPDATE messaging_core.callback_subscriptions SET status='PAUSED', paused_reason=?, paused_at=now(), updated_at=now() WHERE id=?", reason, id.value());
    }

    @Override
    public List<CallbackSubscription> findPausedWithReason(String reason) {
        return jdbc.query("SELECT " + COLUMNS + " FROM messaging_core.callback_subscriptions WHERE status='PAUSED' AND paused_reason=? LIMIT 100",
            this::map, reason);
    }

    @Override
    public void resume(TenantId tenantId, CallbackSubscriptionId id) {
        jdbc.update("UPDATE messaging_core.callback_subscriptions SET status='ACTIVE', paused_reason=NULL, paused_at=NULL, consecutive_failures=0, updated_at=now() WHERE id=? AND tenant_id=?",
            id.value(), tenantId.value());
    }

    @Override
    public int recordFailure(CallbackSubscriptionId id) {
        Integer count = jdbc.queryForObject("UPDATE messaging_core.callback_subscriptions SET consecutive_failures = consecutive_failures + 1 WHERE id=? RETURNING consecutive_failures", Integer.class, id.value());
        return count == null ? 0 : count;
    }

    @Override
    public void recordSuccess(CallbackSubscriptionId id) {
        jdbc.update("UPDATE messaging_core.callback_subscriptions SET consecutive_failures = 0 WHERE id=? AND consecutive_failures <> 0", id.value());
    }

    @Override
    public int encryptLegacySecrets() {
        if (!cipher.configured()) return 0;
        List<Object[]> rows = jdbc.query("SELECT id, secret FROM messaging_core.callback_subscriptions WHERE secret IS NOT NULL AND secret_encrypted IS NULL",
            (rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2)});
        for (Object[] row : rows)
            jdbc.update("UPDATE messaging_core.callback_subscriptions SET secret_encrypted=?, secret=NULL WHERE id=?", cipher.encrypt((String) row[1]), row[0]);
        return rows.size();
    }

    @Override
    public long countPlaintextSecrets() {
        Long count = jdbc.queryForObject("SELECT count(*) FROM messaging_core.callback_subscriptions WHERE secret IS NOT NULL", Long.class);
        return count == null ? 0 : count;
    }

    private CallbackSubscription map(ResultSet rs, int rowNum) throws SQLException {
        byte[] encrypted = rs.getBytes("secret_encrypted");
        String secret = encrypted != null ? cipher.decrypt(encrypted) : rs.getString("secret");
        Timestamp pausedAt = rs.getTimestamp("paused_at");
        return new CallbackSubscription(new CallbackSubscriptionId(rs.getObject("id", UUID.class)), new TenantId(rs.getObject("tenant_id", UUID.class)),
            rs.getString("url"), secret, rs.getTimestamp("created_at").toInstant(), rs.getObject("integration_id", UUID.class), rs.getString("description"),
            CallbackSubscription.Status.valueOf(rs.getString("status")), rs.getInt("contract_version"), rs.getInt("consecutive_failures"),
            rs.getString("paused_reason"), pausedAt == null ? null : pausedAt.toInstant(), rs.getTimestamp("updated_at").toInstant());
    }
}
