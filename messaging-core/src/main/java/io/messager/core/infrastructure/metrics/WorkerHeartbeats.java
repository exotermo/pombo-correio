package io.messager.core.infrastructure.metrics;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/** Each background worker records a beat per tick; health and metrics report how long ago the last one was. */
@Component
public class WorkerHeartbeats {
    private final Map<String, Instant> lastBeat = new ConcurrentHashMap<>();

    public void beat(String worker) { lastBeat.put(worker, Instant.now()); }

    /** @return age of the last beat, or null when the worker has never ticked (e.g. nothing to poll yet). */
    public Duration age(String worker) {
        Instant at = lastBeat.get(worker);
        return at == null ? null : Duration.between(at, Instant.now());
    }

    public Map<String, Instant> snapshot() { return Map.copyOf(lastBeat); }
}
