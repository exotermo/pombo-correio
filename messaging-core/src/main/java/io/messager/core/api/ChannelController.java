package io.messager.core.api;

import io.messager.core.application.ChannelIdentityRepository;
import io.messager.core.application.ChannelAdapterRegistry;
import io.messager.core.application.RegisterChannelUseCase;
import io.messager.core.application.CancelChannelUseCase;
import io.messager.core.application.RepairChannelUseCase;
import io.messager.core.application.AuditEventRepository;
import io.messager.core.domain.AuditEvent;
import io.messager.core.domain.ChannelIdentity;
import io.messager.core.domain.ChannelIdentityId;
import io.messager.core.domain.ChannelType;
import io.messager.core.domain.TenantId;
import io.messager.core.infrastructure.sms.TwilioSmsAdapter;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;

@RestController
@RequestMapping("/api/v1/channels")
public class ChannelController {
    private final RegisterChannelUseCase registerChannel;
    private final ChannelIdentityRepository channels;
    private final ChannelAdapterRegistry adapters;
    private final TwilioSmsAdapter sms;
    private final CancelChannelUseCase cancelChannel;
    private final RepairChannelUseCase repairChannel;
    private final AuditEventRepository audit;

    public ChannelController(RegisterChannelUseCase registerChannel, ChannelIdentityRepository channels, ChannelAdapterRegistry adapters,TwilioSmsAdapter sms, CancelChannelUseCase cancelChannel, RepairChannelUseCase repairChannel, AuditEventRepository audit) {
        this.registerChannel = registerChannel; this.channels = channels; this.adapters = adapters; this.sms=sms; this.cancelChannel=cancelChannel; this.repairChannel=repairChannel; this.audit=audit;
    }

    @PostMapping
    @Operation(summary = "Register channel", description = "WHATSAPP: {\"channelType\":\"WHATSAPP\"} returns QR. TELEGRAM: {\"channelType\":\"TELEGRAM\",\"botToken\":\"123456:secret\"}. DISCORD: {\"channelType\":\"DISCORD\",\"config\":{\"botToken\":\"secret\",\"guildId\":\"123456789012345678\",\"channelId\":\"223456789012345678\"}}. EMAIL config requires address,smtpHost,smtpPort,smtpUser,smtpPassword,smtpSecurity,imapHost,imapPort,imapUser,imapPassword,imapSecurity. SMS config requires accountSid,authToken,fromNumber; response includes webhookUrl. Credentials are encrypted and never returned.")
    @ApiResponse(responseCode = "200", description = "Channel plus current pairing/connection information")
    @ApiResponse(responseCode = "400", description = "validation_error, invalid_bot_token or sms_sender_not_owned {code,message}")
    @ApiResponse(responseCode = "502", description = "channel_external_unavailable or telegram_unavailable {code,message}")
    @ApiResponse(responseCode = "503", description = "credential_key_unavailable {code,message}")
    public ChannelResponse register(@Valid @RequestBody RegisterChannelRequest request, @AuthenticationPrincipal Jwt jwt) {
        TenantId tenantId = currentTenant(jwt);
        var result = registerChannel.register(tenantId, request.channelType(),request.botToken(),request.config());
        audit.append(AuditEvent.of(tenantId, "CHANNEL_CREATED", "CHANNEL", result.channelIdentity().id().value().toString(),
            jwt.getClaimAsString("sub"), "Channel identity created; credentials are encrypted at rest"));
        return response(result.channelIdentity(), result.pairingInfo());
    }

    @GetMapping("/{channelId}")
    @Operation(summary = "Get channel", description = "Returns the tenant-scoped channel and current pairing data.")
    @ApiResponse(responseCode = "404", description = "Channel not found", content = @io.swagger.v3.oas.annotations.media.Content)
    public ChannelResponse get(@PathVariable UUID channelId, @AuthenticationPrincipal Jwt jwt) {
        TenantId tenantId = currentTenant(jwt);
        ChannelIdentity identity = channels.findByIdForTenant(new ChannelIdentityId(channelId), tenantId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "channel not found"));
        return response(identity, adapters.get(identity.channelType()).pairingInfo(identity.id()));
    }

    @PostMapping("/{channelId}/cancel")
    @Operation(summary = "Cancel channel creation", description = "Marks a channel as CANCELED without deleting its identity, credentials, messages, or history. The action is recorded in the audit trail and late pairing events cannot reactivate it.")
    @ApiResponse(responseCode = "200", description = "Channel canceled and retained")
    @ApiResponse(responseCode = "404", description = "Channel not found")
    public ChannelResponse cancel(@PathVariable UUID channelId, @AuthenticationPrincipal Jwt jwt) {
        TenantId tenantId = currentTenant(jwt);
        String actor = jwt.getClaimAsString("sub");
        ChannelIdentity canceled = cancelChannel.cancel(tenantId, new ChannelIdentityId(channelId), actor == null ? "technical-token" : actor);
        return response(canceled, null);
    }

    @PostMapping("/{channelId}/repair")
    @Operation(summary = "Re-pair a WhatsApp channel in place", description = "For a linked device that stopped receiving. Unlinks the current device, keeps its previous session aside and returns the channel in PENDING_PAIRING with a new QR. Channel id, contacts, messages, history and integrations are kept; only the same WhatsApp account is accepted back. Recorded in the audit trail.")
    @ApiResponse(responseCode = "200", description = "Re-pairing started; poll GET /api/v1/channels/{id} for the QR and the CONNECTED status")
    @ApiResponse(responseCode = "400", description = "repair_not_supported (not a WhatsApp channel)")
    @ApiResponse(responseCode = "404", description = "Channel not found")
    @ApiResponse(responseCode = "409", description = "channel_canceled")
    @ApiResponse(responseCode = "502", description = "channel_external_unavailable (the WhatsApp sidecar did not complete it; nothing changed)")
    public ChannelResponse repair(@PathVariable UUID channelId, @AuthenticationPrincipal Jwt jwt) {
        TenantId tenantId = currentTenant(jwt);
        String actor = jwt.getClaimAsString("sub");
        var result = repairChannel.repair(tenantId, new ChannelIdentityId(channelId), actor == null ? "technical-token" : actor);
        return response(result.channelIdentity(), result.pairingInfo());
    }

    @GetMapping
    @Operation(summary = "List channels", description = "Lists channel identities belonging to the authenticated tenant.")
    public List<ChannelSummary> list(@AuthenticationPrincipal Jwt jwt) {
        TenantId tenantId = currentTenant(jwt);
        return channels.findByTenantId(tenantId).stream().map(ChannelSummary::from).toList();
    }

    private static TenantId currentTenant(Jwt jwt) { return TokenClaims.tenant(jwt); }

    private ChannelResponse response(ChannelIdentity identity,io.messager.core.application.ChannelAdapter.PairingInfo pairingInfo) {
        return ChannelResponse.from(identity,pairingInfo,
            identity.channelType()==ChannelType.SMS ? sms.webhookUrl(identity.id()) : null);
    }

    public record RegisterChannelRequest(@NotNull ChannelType channelType, @Size(max = 200) String botToken,
                                         Map<String,String> config) { }

    public record ChannelSummary(String id, String channelType, String status, String externalRef, String createdAt) {
        static ChannelSummary from(ChannelIdentity identity) {
            return new ChannelSummary(identity.id().value().toString(), identity.channelType().name(),
                identity.status().name(), identity.externalRef(), identity.createdAt().toString());
        }
    }

    public record ChannelResponse(String id, String channelType, String status, String externalRef,
                                   String qrCode, String pairingCode, String webhookUrl) {
        static ChannelResponse from(ChannelIdentity identity, io.messager.core.application.ChannelAdapter.PairingInfo pairingInfo,String webhookUrl) {
            return new ChannelResponse(identity.id().value().toString(), identity.channelType().name(),
                identity.status().name(), identity.externalRef(),
                pairingInfo == null ? null : pairingInfo.qrCode(),
                pairingInfo == null ? null : pairingInfo.pairingCode(),webhookUrl);
        }
    }
}
