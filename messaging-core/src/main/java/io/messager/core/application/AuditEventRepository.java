package io.messager.core.application;

import io.messager.core.domain.AuditEvent;
import io.messager.core.domain.TenantId;
import java.time.Instant;
import java.util.List;

public interface AuditEventRepository {
    void append(AuditEvent event);
    List<AuditEvent> findByTenantId(TenantId tenantId, int limit);

    /** Tenant-scoped filtered page; every filter is optional. */
    Page search(TenantId tenantId, Filter filter, int page, int size);

    record Filter(Instant from, Instant to, String action, String actor, String integrationId,
                  String resourceType, String resourceId, String result, String requestId, String text) {
        public static Filter none() { return new Filter(null, null, null, null, null, null, null, null, null, null); }
    }

    record Page(List<AuditEvent> items, long total) { }
}
