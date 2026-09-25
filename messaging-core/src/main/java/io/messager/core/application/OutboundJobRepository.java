package io.messager.core.application;

import io.messager.core.domain.JobStatus;
import io.messager.core.domain.OutboundJob;
import io.messager.core.domain.OutboundMessageId;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

// Mirrors the etapa 6.5 execution_jobs design (ADR-013, Hermes repo), applied to outbound
// message delivery: Postgres is the durable source of truth, Claim is a belt-and-suspenders
// status-guarded atomic UPDATE (not a version-precondition the caller already held), and
// ListClaimable/RequeueOrphaned back a worker that both polls new work and recovers jobs
// orphaned by a crashed worker.
public interface OutboundJobRepository {
    void insert(OutboundJob job);
    Optional<OutboundJob> findById(OutboundMessageId id);
    Optional<OutboundJob> claim(OutboundMessageId id, String workerId, Duration leaseDuration);
    void markRunning(OutboundMessageId id);
    void markDone(OutboundMessageId id);

    // Terminal failure (no more retries) — distinct from a transient failure, which goes
    // through retryOrDead instead.
    void markFailed(OutboundMessageId id, String message);

    // Moves the job to RETRY (with backoff) if attempts remain, or DEAD if max_attempts is
    // exhausted — the outcome of a transient send failure, decided atomically in SQL so two
    // concurrent callers can't both decide differently for the same row. Returns which of the
    // two it became, so the caller knows whether to also mark the OutboundMessage terminally
    // FAILED (only on DEAD — a RETRY must leave the message as-is, since it isn't done yet).
    JobStatus retryOrDead(OutboundMessageId id, String message);

    List<OutboundMessageId> listClaimable(int limit);
    List<OutboundMessageId> requeueOrphaned();
}
