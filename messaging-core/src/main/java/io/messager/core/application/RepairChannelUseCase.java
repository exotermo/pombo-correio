package io.messager.core.application;

import io.messager.core.domain.AuditEvent;
import io.messager.core.domain.ChannelIdentity;
import io.messager.core.domain.ChannelIdentityId;
import io.messager.core.domain.ChannelStatus;
import io.messager.core.domain.ChannelType;
import io.messager.core.domain.TenantId;
import org.springframework.http.HttpStatus;

/**
 * Re-pairs a WhatsApp channel in place: same channel id, same messages, contacts, history and integrations. The sidecar
 * unlinks the current device, keeps its old session aside and shows a new QR; only the same WhatsApp account is accepted
 * back. Used when the linked device stops receiving (e.g. the operator's own commands no longer arrive).
 */
public class RepairChannelUseCase {
    private final ChannelIdentityRepository channels;
    private final ChannelAdapterRegistry adapters;
    private final AuditEventRepository audit;

    public RepairChannelUseCase(ChannelIdentityRepository channels, ChannelAdapterRegistry adapters, AuditEventRepository audit) {
        this.channels = channels;
        this.adapters = adapters;
        this.audit = audit;
    }

    public Result repair(TenantId tenantId, ChannelIdentityId id, String actorId) {
        ChannelIdentity current = channels.findByIdForTenant(id, tenantId)
            .orElseThrow(() -> new java.util.NoSuchElementException("channel not found"));
        if (current.channelType() != ChannelType.WHATSAPP)
            throw new ApiProblem(HttpStatus.BAD_REQUEST, "repair_not_supported", "only WhatsApp channels can be re-paired");
        if (current.status() == ChannelStatus.CANCELED)
            throw new ApiProblem(HttpStatus.CONFLICT, "channel_canceled", "a canceled channel cannot be re-paired");
        ChannelAdapter.PairingInfo pairing;
        try {
            pairing = adapters.get(current.channelType()).repairPairing(current.id(), current.externalRef());
        } catch (UnsupportedOperationException e) {
            throw new ApiProblem(HttpStatus.BAD_REQUEST, "repair_not_supported", "this channel adapter cannot re-pair");
        } catch (RuntimeException e) {
            // the status stays as it was: nothing changed on the WhatsApp side either
            throw new ApiProblem(HttpStatus.BAD_GATEWAY, "channel_external_unavailable", "the WhatsApp sidecar did not complete the repair");
        }
        ChannelIdentity repairing = channels.save(current.repairing());
        audit.append(AuditEvent.of(tenantId, "CHANNEL_REPAIR_REQUESTED", "CHANNEL", id.value().toString(), actorId,
            "Same-channel re-pairing started from " + current.status() + "; previous session kept by the sidecar; messages and history preserved"));
        return new Result(repairing, pairing);
    }

    public record Result(ChannelIdentity channelIdentity, ChannelAdapter.PairingInfo pairingInfo) { }
}
