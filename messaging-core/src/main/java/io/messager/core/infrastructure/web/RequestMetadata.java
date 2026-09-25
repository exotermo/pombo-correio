package io.messager.core.infrastructure.web;

import java.util.Optional;

/**
 * Per-request context (request id, caller ip, tenant/integration/actor once authenticated) kept
 * in a ThreadLocal so audit writes, logs and metrics can be enriched without threading it through
 * every use case. Workers run outside a request and simply see {@link #current()} as empty.
 */
public final class RequestMetadata {
    public record Snapshot(String requestId, String ip, String method, String path,
                           String tenantId, String integrationId, String actor) { }

    private static final ThreadLocal<Snapshot> CURRENT = new ThreadLocal<>();

    private RequestMetadata() { }

    public static void set(Snapshot snapshot) { CURRENT.set(snapshot); }
    public static void clear() { CURRENT.remove(); }
    public static Optional<Snapshot> current() { return Optional.ofNullable(CURRENT.get()); }
    public static String requestId() { return current().map(Snapshot::requestId).orElse(null); }

    public static void authenticated(String tenantId, String integrationId, String actor) {
        current().ifPresent(s -> CURRENT.set(new Snapshot(s.requestId(), s.ip(), s.method(), s.path(), tenantId, integrationId, actor)));
    }
}
