package io.messager.core.infrastructure.worker;

import io.messager.core.application.CallbackDeliveryRepository;
import io.messager.core.application.DeliverCallbackUseCase;
import io.messager.core.domain.CallbackDeliveryId;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

// Same Postgres-poll pattern as OutboundWorker, applied to callback delivery (etapa W9).
@Component
public class CallbackWorker {
    private static final Logger log = LoggerFactory.getLogger(CallbackWorker.class);
    private static final int BATCH_SIZE = 20;

    private final CallbackDeliveryRepository deliveries;
    private final DeliverCallbackUseCase deliverCallback;

    public CallbackWorker(CallbackDeliveryRepository deliveries, DeliverCallbackUseCase deliverCallback) {
        this.deliveries = deliveries;
        this.deliverCallback = deliverCallback;
    }

    private io.messager.core.infrastructure.metrics.WorkerHeartbeats heartbeats;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setHeartbeats(io.messager.core.infrastructure.metrics.WorkerHeartbeats heartbeats) { this.heartbeats = heartbeats; }

    @Scheduled(fixedDelay = 2000)
    public void tick() {
        if (heartbeats != null) heartbeats.beat("callback");
        try {
            var requeued = deliveries.requeueOrphaned();
            if (!requeued.isEmpty()) log.warn("requeued {} orphaned callback delivery(ies)", requeued.size());
        } catch (RuntimeException exception) {
            log.error("callback worker: requeueOrphaned failed", exception);
        }

        List<CallbackDeliveryId> claimable;
        try {
            claimable = deliveries.listClaimable(BATCH_SIZE);
        } catch (RuntimeException exception) {
            log.error("callback worker: listClaimable failed", exception);
            return;
        }
        for (CallbackDeliveryId id : claimable) {
            try {
                deliverCallback.process(id);
            } catch (RuntimeException exception) {
                log.error("callback worker: processing delivery {} failed", id.value(), exception);
            }
        }
    }
}
