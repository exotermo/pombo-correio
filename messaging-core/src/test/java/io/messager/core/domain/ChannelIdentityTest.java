package io.messager.core.domain;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ChannelIdentityTest {

    @Test
    void pendingPairingStartsInPendingPairing() {
        ChannelIdentity ci = ChannelIdentity.pendingPairing(TenantId.newId(), ChannelType.WHATSAPP);
        assertEquals(ChannelStatus.PENDING_PAIRING, ci.status());
        assertNull(ci.externalRef());
        assertEquals(0L, ci.version());
    }

    @Test
    void connectedFromPendingPairingSetsExternalRefAndPairedAt() {
        ChannelIdentity ci = ChannelIdentity.pendingPairing(TenantId.newId(), ChannelType.WHATSAPP);
        ChannelIdentity connected = ci.connected("+5511999999999");
        assertEquals(ChannelStatus.CONNECTED, connected.status());
        assertEquals("+5511999999999", connected.externalRef());
        assertNotNull(connected.pairedAt());
    }

    @Test
    void connectedFromDisconnectedIsAllowed() {
        ChannelIdentity ci = ChannelIdentity.pendingPairing(TenantId.newId(), ChannelType.WHATSAPP)
            .connected("+5511999999999")
            .disconnected();
        assertDoesNotThrow(() -> ci.connected("+5511999999999"));
    }

    @Test
    void connectedFromConnectedIsIdempotent() {
        // A duplicate/late "connected" confirmation (e.g. sidecar restarts and reconnects a
        // session whose DB row already says CONNECTED) must be a no-op, not a 409 — see
        // InternalWhatsAppController.connection().
        ChannelIdentity ci = ChannelIdentity.pendingPairing(TenantId.newId(), ChannelType.WHATSAPP)
            .connected("+5511999999999");
        ChannelIdentity reconfirmed = assertDoesNotThrow(() -> ci.connected("+5511999999999"));
        assertEquals(ChannelStatus.CONNECTED, reconfirmed.status());
        assertEquals("+5511999999999", reconfirmed.externalRef());
    }

    @Test
    void withVersionOnlyChangesVersion() {
        ChannelIdentity ci = ChannelIdentity.pendingPairing(TenantId.newId(), ChannelType.WHATSAPP).withVersion(5);
        assertEquals(5L, ci.version());
        assertEquals(ChannelStatus.PENDING_PAIRING, ci.status());
    }

    @Test
    void repairingGoesBackToPendingPairingKeepingTheAccount() {
        ChannelIdentity connected = ChannelIdentity.pendingPairing(TenantId.newId(), ChannelType.WHATSAPP).connected("5541999999999:12@s.whatsapp.net");
        ChannelIdentity repairing = connected.repairing();
        assertEquals(ChannelStatus.PENDING_PAIRING, repairing.status());
        assertEquals(connected.id(), repairing.id());
        assertEquals("5541999999999:12@s.whatsapp.net", repairing.externalRef());
        assertEquals(connected.pairedAt(), repairing.pairedAt());
        assertEquals(ChannelStatus.CONNECTED, repairing.connected("5541999999999:13@s.whatsapp.net").status());
    }

    @Test
    void canceledChannelCannotBeRepaired() {
        ChannelIdentity canceled = ChannelIdentity.pendingPairing(TenantId.newId(), ChannelType.WHATSAPP).canceled();
        assertThrows(InvalidChannelTransitionException.class, canceled::repairing);
    }
}
