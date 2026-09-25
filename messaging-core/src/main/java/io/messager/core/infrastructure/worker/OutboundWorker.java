package io.messager.core.infrastructure.worker;

import io.messager.core.application.OutboundJobRepository;
import io.messager.core.application.ProcessOutboundJobUseCase;
import io.messager.core.domain.OutboundMessageId;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

// Postgres-poll worker for the outbound message queue (etapa W6). No Redis wiring in this
// slice — a fixed-delay poll is the entire dispatch mechanism, which per ADR-013's own
// design is a complete, correct fallback on its own (Redis would only add lower latency, not
// correctness); see README for the tradeoff. Each tick both recovers orphaned jobs (a worker
// that crashed mid-send) and drives newly claimable ones — the same code path handles both,
// exactly like the sweeper in the Hermes repo's etapa 6.5.
@Component
public class OutboundWorker {
    private static final Logger log = LoggerFactory.getLogger(OutboundWorker.class);
    private static final int BATCH_SIZE = 20;

    private final OutboundJobRepository jobs;
    private final ProcessOutboundJobUseCase processJob;

    public OutboundWorker(OutboundJobRepository jobs, ProcessOutboundJobUseCase processJob) {
        this.jobs = jobs;
        this.processJob = processJob;
    }

    private io.messager.core.infrastructure.metrics.WorkerHeartbeats heartbeats;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setHeartbeats(io.messager.core.infrastructure.metrics.WorkerHeartbeats heartbeats) { this.heartbeats = heartbeats; }

    @Scheduled(fixedDelay = 2000)
    public void tick() {
        if (heartbeats != null) heartbeats.beat("outbound");
        try {
            var requeued = jobs.requeueOrphaned();
            if (!requeued.isEmpty()) log.warn("requeued {} orphaned outbound job(s)", requeued.size());
        } catch (RuntimeException exception) {
            log.error("outbound worker: requeueOrphaned failed", exception);
        }

        List<OutboundMessageId> claimable;
        try {
            claimable = jobs.listClaimable(BATCH_SIZE);
        } catch (RuntimeException exception) {
            log.error("outbound worker: listClaimable failed", exception);
            return;
        }
        for (OutboundMessageId id : claimable) {
            try {
                processJob.process(id);
            } catch (RuntimeException exception) {
                log.error("outbound worker: processing job {} failed", id.value(), exception);
            }
        }
    }
}
