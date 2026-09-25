package io.messager.core.infrastructure.persistence;

import io.messager.core.application.OutboundJobRepository;
import io.messager.core.domain.JobStatus;
import io.messager.core.domain.OutboundJob;
import io.messager.core.domain.OutboundMessageId;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class JdbcOutboundJobStore implements OutboundJobRepository {
    private final JdbcTemplate jdbc;

    public JdbcOutboundJobStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insert(OutboundJob job) {
        jdbc.update("""
            INSERT INTO messaging_core.outbound_jobs
                (id, outbound_message_id, status, priority, attempt, max_attempts, available_at,
                 claimed_by, claimed_at, lease_expires_at, last_error, created_at, updated_at, version)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)
            """, job.id().value(), job.outboundMessageId().value(), job.status().name(), job.priority(),
            job.attempt(), job.maxAttempts(), Timestamp.from(job.availableAt()), job.claimedBy(),
            job.claimedAt() == null ? null : Timestamp.from(job.claimedAt()),
            job.leaseExpiresAt() == null ? null : Timestamp.from(job.leaseExpiresAt()), job.lastError(),
            Timestamp.from(job.createdAt()), Timestamp.from(job.updatedAt()), job.version());
    }

    @Override
    public Optional<OutboundJob> findById(OutboundMessageId id) {
        return jdbc.query("""
            SELECT id, outbound_message_id, status, priority, attempt, max_attempts, available_at,
                   claimed_by, claimed_at, lease_expires_at, last_error, created_at, updated_at, version
              FROM messaging_core.outbound_jobs WHERE id = ?
            """, JdbcOutboundJobStore::map, id.value()).stream().findFirst();
    }

    // Belt-and-suspenders status-guarded atomic UPDATE — same pattern as ADR-013 in the Hermes
    // repo: the race is resolved entirely by Postgres row locking during this UPDATE, not by a
    // version precondition the caller already held.
    @Override
    public Optional<OutboundJob> claim(OutboundMessageId id, String workerId, Duration leaseDuration) {
        Instant now = Instant.now();
        Instant leaseExpiresAt = now.plus(leaseDuration);
        return jdbc.query("""
            UPDATE messaging_core.outbound_jobs
               SET status = 'CLAIMED', claimed_by = ?, claimed_at = ?, lease_expires_at = ?, updated_at = ?, version = version + 1
             WHERE id = ? AND status IN ('PENDING','RETRY')
             RETURNING id, outbound_message_id, status, priority, attempt, max_attempts, available_at,
                       claimed_by, claimed_at, lease_expires_at, last_error, created_at, updated_at, version
            """, JdbcOutboundJobStore::map, workerId, Timestamp.from(now), Timestamp.from(leaseExpiresAt),
            Timestamp.from(now), id.value()).stream().findFirst();
    }

    @Override
    public void markRunning(OutboundMessageId id) {
        jdbc.update("UPDATE messaging_core.outbound_jobs SET status = 'RUNNING', updated_at = now(), version = version + 1 WHERE id = ?", id.value());
    }

    @Override
    public void markDone(OutboundMessageId id) {
        jdbc.update("UPDATE messaging_core.outbound_jobs SET status = 'DONE', updated_at = now(), version = version + 1 WHERE id = ?", id.value());
    }

    @Override
    public void markFailed(OutboundMessageId id, String message) {
        jdbc.update("UPDATE messaging_core.outbound_jobs SET status = 'FAILED', last_error = ?, updated_at = now(), version = version + 1 WHERE id = ?", message, id.value());
    }

    @Override
    public JobStatus retryOrDead(OutboundMessageId id, String message) {
        String status = jdbc.queryForObject("""
            UPDATE messaging_core.outbound_jobs
               SET status = CASE WHEN attempt + 1 >= max_attempts THEN 'DEAD' ELSE 'RETRY' END,
                   attempt = attempt + 1,
                   available_at = now() + (LEAST(attempt + 1, 6) * interval '10 seconds'),
                   last_error = ?,
                   updated_at = now(),
                   version = version + 1
             WHERE id = ?
             RETURNING status
            """, String.class, message, id.value());
        return JobStatus.valueOf(status);
    }

    @Override
    public List<OutboundMessageId> listClaimable(int limit) {
        return jdbc.query("""
            SELECT id FROM messaging_core.outbound_jobs
             WHERE status IN ('PENDING','RETRY') AND available_at <= now()
             ORDER BY priority DESC, created_at ASC
             LIMIT ?
            """, (rs, rowNum) -> new OutboundMessageId(rs.getObject("id", UUID.class)), limit);
    }

    // Crash recovery (etapa W6, mirrors the sweeper from ADR-013): jobs stuck CLAIMED/RUNNING
    // past their lease get requeued into RETRY (with backoff) or DEAD, purely from Postgres
    // state — never depends on Redis or any in-memory worker registry.
    @Override
    public List<OutboundMessageId> requeueOrphaned() {
        return jdbc.query("""
            UPDATE messaging_core.outbound_jobs
               SET status = CASE WHEN attempt + 1 >= max_attempts THEN 'DEAD' ELSE 'RETRY' END,
                   attempt = attempt + 1,
                   available_at = now() + (LEAST(attempt + 1, 6) * interval '10 seconds'),
                   last_error = 'lease expired, requeued by sweeper',
                   updated_at = now(),
                   version = version + 1
             WHERE status IN ('CLAIMED','RUNNING') AND lease_expires_at < now()
             RETURNING id, status
            """, (rs, rowNum) -> {
                if (!"RETRY".equals(rs.getString("status"))) return null;
                return new OutboundMessageId(rs.getObject("id", UUID.class));
            }).stream().filter(java.util.Objects::nonNull).toList();
    }

    private static OutboundJob map(ResultSet rs, int rowNum) throws SQLException {
        Timestamp claimedAt = rs.getTimestamp("claimed_at");
        Timestamp leaseExpiresAt = rs.getTimestamp("lease_expires_at");
        return new OutboundJob(
            new OutboundMessageId(rs.getObject("id", UUID.class)),
            new OutboundMessageId(rs.getObject("outbound_message_id", UUID.class)),
            JobStatus.valueOf(rs.getString("status")), rs.getShort("priority"), rs.getInt("attempt"),
            rs.getInt("max_attempts"), rs.getTimestamp("available_at").toInstant(), rs.getString("claimed_by"),
            claimedAt == null ? null : claimedAt.toInstant(), leaseExpiresAt == null ? null : leaseExpiresAt.toInstant(),
            rs.getString("last_error"), rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant(),
            rs.getLong("version"));
    }
}
