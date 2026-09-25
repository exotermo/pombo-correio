package io.messager.core.application;

import io.messager.core.domain.AuditEvent;
import io.messager.core.domain.ChannelIdentity;
import io.messager.core.domain.ChannelIdentityId;
import io.messager.core.domain.ChannelStatus;
import io.messager.core.domain.TenantId;
import org.springframework.transaction.annotation.Transactional;

/** Cancels pairing without deleting the channel or its credentials/history. */
public class CancelChannelUseCase {
    private final ChannelIdentityRepository channels;
    private final AuditEventRepository audit;

    public CancelChannelUseCase(ChannelIdentityRepository channels, AuditEventRepository audit) {
        this.channels = channels;
        this.audit = audit;
    }

    @Transactional
    public ChannelIdentity cancel(TenantId tenantId, ChannelIdentityId id, String actorId) {
        ChannelIdentity current = channels.findByIdForTenant(id, tenantId)
            .orElseThrow(() -> new java.util.NoSuchElementException("channel not found"));
        if (current.status() != ChannelStatus.CANCELED) {
            ChannelIdentity canceled = channels.save(current.canceled());
            audit.append(AuditEvent.of(tenantId, "CHANNEL_CANCELED", "CHANNEL", id.value().toString(), actorId,
                "Channel creation/pairing was canceled; original record retained"));
            return canceled;
        }
        audit.append(AuditEvent.of(tenantId, "CHANNEL_CANCEL_REQUESTED_AGAIN", "CHANNEL", id.value().toString(), actorId,
            "Channel was already canceled; no data was deleted"));
        return current;
    }
}
