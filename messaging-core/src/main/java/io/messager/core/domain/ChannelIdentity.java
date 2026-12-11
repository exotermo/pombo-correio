package io.messager.core.domain;

import java.time.Instant;
import java.util.Set;

// externalRef is null until the sidecar confirms pairing (Baileys doesn't always know the
// phone number up front — it's learned from the connection event) and populated once known.
public record ChannelIdentity(ChannelIdentityId id, TenantId tenantId, ChannelType channelType,
                               String externalRef, ChannelStatus status, Instant createdAt,
                               Instant pairedAt, long version) {

    // CONNECTED is included so a duplicate/late "connected" confirmation — e.g. the sidecar
    // restarts and reconnects a session whose DB row already says CONNECTED, since the
    // in-memory socket was lost but the row wasn't — is an idempotent no-op instead of a 409.
    // Baileys can legitimately re-fire this event without any real state change.
    private static final Set<ChannelStatus> CONNECTABLE_FROM = Set.of(ChannelStatus.PENDING_PAIRING, ChannelStatus.DISCONNECTED, ChannelStatus.CONNECTED);

    public ChannelIdentity {
        if (tenantId == null) throw new IllegalArgumentException("channel identity tenantId is required");
        if (channelType == null) throw new IllegalArgumentException("channel identity channelType is required");
    }

    public static ChannelIdentity pendingPairing(TenantId tenantId, ChannelType channelType) {
        return new ChannelIdentity(ChannelIdentityId.newId(), tenantId, channelType, null,
            ChannelStatus.PENDING_PAIRING, Instant.now(), null, 0L);
    }

    public ChannelIdentity connected(String externalRef) {
        if (!CONNECTABLE_FROM.contains(status)) throw new InvalidChannelTransitionException(status, ChannelStatus.CONNECTED);
        return new ChannelIdentity(id, tenantId, channelType, externalRef, ChannelStatus.CONNECTED, createdAt, Instant.now(), version);
    }

    public ChannelIdentity disconnected() {
        return new ChannelIdentity(id, tenantId, channelType, externalRef, ChannelStatus.DISCONNECTED, createdAt, pairedAt, version);
    }

    /** Same-channel re-pairing: back to PENDING_PAIRING, keeping the account it had (externalRef) and pairedAt. */
    public ChannelIdentity repairing() {
        if (status == ChannelStatus.CANCELED) throw new InvalidChannelTransitionException(status, ChannelStatus.PENDING_PAIRING);
        return new ChannelIdentity(id, tenantId, channelType, externalRef, ChannelStatus.PENDING_PAIRING, createdAt, pairedAt, version);
    }

    public ChannelIdentity canceled() {
        return new ChannelIdentity(id, tenantId, channelType, externalRef, ChannelStatus.CANCELED, createdAt, pairedAt, version);
    }

    public ChannelIdentity withVersion(long newVersion) {
        return new ChannelIdentity(id, tenantId, channelType, externalRef, status, createdAt, pairedAt, newVersion);
    }
}
