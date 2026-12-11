package io.messager.core.application;

import static org.junit.jupiter.api.Assertions.*;

import io.messager.core.domain.AuditEvent;
import io.messager.core.domain.ChannelIdentity;
import io.messager.core.domain.ChannelIdentityId;
import io.messager.core.domain.ChannelStatus;
import io.messager.core.domain.ChannelType;
import io.messager.core.domain.TenantId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class RepairChannelUseCaseTest {
    private final TenantId tenant = TenantId.newId();
    private final Map<ChannelIdentityId, ChannelIdentity> stored = new HashMap<>();
    private final List<AuditEvent> events = new ArrayList<>();
    private final List<String> repairCalls = new ArrayList<>();
    private RuntimeException sidecarFailure;

    private final ChannelIdentityRepository channels = new ChannelIdentityRepository() {
        public ChannelIdentity save(ChannelIdentity c) { stored.put(c.id(), c); return c; }
        public Optional<ChannelIdentity> findById(ChannelIdentityId id) { return Optional.ofNullable(stored.get(id)); }
        public Optional<ChannelIdentity> findByIdForTenant(ChannelIdentityId id, TenantId t) {
            return findById(id).filter(c -> c.tenantId().equals(t));
        }
        public List<ChannelIdentity> findByTenantId(TenantId t) { return List.copyOf(stored.values()); }
        public List<ChannelIdentity> findByChannelType(ChannelType type) { return List.copyOf(stored.values()); }
    };
    private final AuditEventRepository audit = new AuditEventRepository() {
        public void append(AuditEvent e) { events.add(e); }
        public List<AuditEvent> findByTenantId(TenantId t, int limit) { return events; }
        public Page search(TenantId t, Filter f, int page, int size) { return new Page(events, events.size()); }
    };
    private final ChannelAdapter whatsapp = new ChannelAdapter() {
        public ChannelType channelType() { return ChannelType.WHATSAPP; }
        public PairingInfo startPairing(ChannelIdentityId id) { return new PairingInfo("qr", null); }
        public String sendMessage(ChannelIdentityId id, String to, String text) { return "x"; }
        @Override public PairingInfo repairPairing(ChannelIdentityId id, String expected) {
            if (sidecarFailure != null) throw sidecarFailure;
            repairCalls.add(id.value() + "|" + expected);
            return new PairingInfo("qr-novo", null);
        }
    };
    private final ChannelAdapter telegram = new ChannelAdapter() {
        public ChannelType channelType() { return ChannelType.TELEGRAM; }
        public PairingInfo startPairing(ChannelIdentityId id) { return null; }
        public String sendMessage(ChannelIdentityId id, String to, String text) { return "x"; }
    };
    private final RepairChannelUseCase useCase = new RepairChannelUseCase(channels, new ChannelAdapterRegistry(List.of(whatsapp, telegram)), audit);

    private ChannelIdentity connectedWhatsApp() {
        return channels.save(ChannelIdentity.pendingPairing(tenant, ChannelType.WHATSAPP).connected("5541999999999:12@s.whatsapp.net"));
    }

    @Test
    void connectedChannelGoesBackToPairingWithTheSameIdAndExpectedAccount() {
        ChannelIdentity channel = connectedWhatsApp();
        var result = useCase.repair(tenant, channel.id(), "operador");
        assertEquals(ChannelStatus.PENDING_PAIRING, result.channelIdentity().status());
        assertEquals(channel.id(), result.channelIdentity().id());
        assertEquals("qr-novo", result.pairingInfo().qrCode());
        assertEquals(List.of(channel.id().value() + "|5541999999999:12@s.whatsapp.net"), repairCalls);
        assertEquals(ChannelStatus.PENDING_PAIRING, stored.get(channel.id()).status());
        assertEquals("CHANNEL_REPAIR_REQUESTED", events.get(0).action());
        assertEquals("operador", events.get(0).actorId());
    }

    @Test
    void disconnectedAndPendingChannelsCanBeRepaired() {
        ChannelIdentity disconnected = channels.save(connectedWhatsApp().disconnected());
        assertEquals(ChannelStatus.PENDING_PAIRING, useCase.repair(tenant, disconnected.id(), "op").channelIdentity().status());
        // stuck in pairing (e.g. the sidecar restarted before the QR was scanned): a repair just starts a new QR
        assertEquals(ChannelStatus.PENDING_PAIRING, useCase.repair(tenant, disconnected.id(), "op").channelIdentity().status());
        assertEquals(2, repairCalls.size());
    }

    @Test
    void canceledChannelIsRefusedWithoutCallingTheSidecar() {
        ChannelIdentity canceled = channels.save(connectedWhatsApp().canceled());
        ApiProblem problem = assertThrows(ApiProblem.class, () -> useCase.repair(tenant, canceled.id(), "op"));
        assertEquals(HttpStatus.CONFLICT, problem.status());
        assertEquals("channel_canceled", problem.code());
        assertTrue(repairCalls.isEmpty());
        assertTrue(events.isEmpty());
    }

    @Test
    void onlyWhatsAppCanBeRepaired() {
        ChannelIdentity tg = channels.save(ChannelIdentity.pendingPairing(tenant, ChannelType.TELEGRAM).connected("bot"));
        ApiProblem problem = assertThrows(ApiProblem.class, () -> useCase.repair(tenant, tg.id(), "op"));
        assertEquals(HttpStatus.BAD_REQUEST, problem.status());
        assertEquals("repair_not_supported", problem.code());
    }

    @Test
    void sidecarFailureLeavesTheChannelAsItWas() {
        ChannelIdentity channel = connectedWhatsApp();
        sidecarFailure = new IllegalStateException("sidecar down");
        ApiProblem problem = assertThrows(ApiProblem.class, () -> useCase.repair(tenant, channel.id(), "op"));
        assertEquals(HttpStatus.BAD_GATEWAY, problem.status());
        assertEquals(ChannelStatus.CONNECTED, stored.get(channel.id()).status());
        assertTrue(events.isEmpty());
    }

    @Test
    void otherTenantsChannelIsNotFound() {
        ChannelIdentity channel = connectedWhatsApp();
        assertThrows(NoSuchElementException.class, () -> useCase.repair(TenantId.newId(), channel.id(), "op"));
    }
}
