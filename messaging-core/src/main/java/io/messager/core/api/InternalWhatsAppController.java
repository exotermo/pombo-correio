package io.messager.core.api;

import io.messager.core.application.ChannelIdentityRepository;
import io.messager.core.application.ReceiveInboundMessageUseCase;
import io.messager.core.domain.*;
import io.messager.core.infrastructure.security.WhatsAppProperties;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

// Never publicly exposed (see compose.yml/README): reachable only from whatsapp-sidecar over
// the internal Docker network, and even then every route but none here requires the shared
// X-Internal-Token — the network boundary alone is never treated as authentication.
@RestController
@RequestMapping("/internal/whatsapp")
public class InternalWhatsAppController {
    private final ChannelIdentityRepository channels;
    private final ReceiveInboundMessageUseCase receiveInboundMessage;
    private final WhatsAppProperties properties;

    public InternalWhatsAppController(ChannelIdentityRepository channels, ReceiveInboundMessageUseCase receiveInboundMessage, WhatsAppProperties properties) {
        this.channels = channels;
        this.receiveInboundMessage = receiveInboundMessage;
        this.properties = properties;
    }

    @PostMapping("/connection-events")
    @io.swagger.v3.oas.annotations.Operation(summary = "WhatsApp sidecar connection event (internal)", description = "Internal, sidecar-only (X-Internal-Token). Body: {channelIdentityId,status:CONNECTED|DISCONNECTED,phoneNumber}. Not part of the public API surface.")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void connection(@RequestHeader(value = "X-Internal-Token", required = false) String token, @Valid @RequestBody ConnectionEvent event) {
        requireInternalToken(token);
        ChannelIdentity current = channels.findById(new ChannelIdentityId(parseUuid(event.channelIdentityId())))
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (current.channelType() != ChannelType.WHATSAPP) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        // Cancellation is terminal for the pairing workflow. A late sidecar event must not
        // resurrect a record that the operator explicitly canceled.
        if (current.status() == io.messager.core.domain.ChannelStatus.CANCELED) return;
        if ("CONNECTED".equals(event.status())) channels.save(current.connected(event.phoneNumber()));
        else if ("DISCONNECTED".equals(event.status())) channels.save(current.disconnected());
        else throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    }

    // Deliberately does nothing beyond persisting (see ReceiveInboundMessageUseCase) — no LLM,
    // no tool execution, no automation triggered from an inbound message at this stage.
    @PostMapping("/inbound-messages")
    @io.swagger.v3.oas.annotations.Operation(summary = "WhatsApp sidecar inbound message (internal)", description = "Internal, sidecar-only (X-Internal-Token). Persists the message idempotently and, for allowed contacts, enqueues webhook deliveries.")
    public ResponseEntity<InboundMessageResponse> inboundMessage(@RequestHeader(value = "X-Internal-Token", required = false) String token,
                                                                   @Valid @RequestBody InboundMessageRequest request) {
        requireInternalToken(token);
        ChannelIdentityId channelIdentityId = new ChannelIdentityId(parseUuid(request.channelIdentityId()));
        ChannelIdentity identity = channels.findById(channelIdentityId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (identity.channelType() != ChannelType.WHATSAPP) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "channel is not a WhatsApp channel");

        java.util.List<io.messager.core.domain.InboundAttachment> files = attachments(request);
        if ((request.text() == null || request.text().isBlank()) && files.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "text or attachment is required");
        }

        ReceiveInboundMessageUseCase.Result result;
        try {
            result = receiveInboundMessage.receive(channelIdentityId, request.externalMessageId(), request.from(), request.text(), files,
                sentAt(request.sentAt()), true);
        } catch (ReceiveInboundMessageUseCase.ChannelNotFoundException exception) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "channel not found");
        } catch (ReceiveInboundMessageUseCase.ChannelTypeMismatchException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "channel is not a WhatsApp channel");
        } catch (ReceiveInboundMessageUseCase.ChannelNotConnectedException exception) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "channel is not connected");
        } catch (ResponseStatusException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            // Never leak DB/constraint details to a caller, even an internal one.
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "failed to process inbound message");
        }

        return ResponseEntity.status(HttpStatus.ACCEPTED).body(new InboundMessageResponse(result.duplicate()));
    }

    /** The sender's timestamp, if sane: ISO-8601, not in the future (5 min of clock skew allowed). Anything else = unknown. */
    static java.time.Instant sentAt(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            java.time.Instant t = java.time.Instant.parse(raw.trim());
            return t.isAfter(java.time.Instant.now().plusSeconds(300)) ? null : t;
        } catch (java.time.format.DateTimeParseException e) {
            return null;
        }
    }

    // Images only, small, at most 3 — anything else is a sidecar bug or an abuse attempt and is refused as a whole.
    private static java.util.List<io.messager.core.domain.InboundAttachment> attachments(InboundMessageRequest request) {
        if (request.attachments() == null || request.attachments().isEmpty()) return java.util.List.of();
        try {
            var files = request.attachments().stream().map(a -> new io.messager.core.domain.InboundAttachment(
                a.filename(), a.contentType(), java.util.Base64.getDecoder().decode(a.contentBase64() == null ? "" : a.contentBase64()))).toList();
            io.messager.core.domain.InboundAttachment.validate(files);
            return files;
        } catch (IllegalArgumentException invalid) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid attachment");
        }
    }

    private void requireInternalToken(String token) {
        if (token == null || properties.internalToken() == null
            || !MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8), properties.internalToken().getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
    }

    private static UUID parseUuid(String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid UUID");
        }
    }

    public record ConnectionEvent(@NotBlank String channelIdentityId, @NotBlank String status, String phoneNumber) { }

    // Limits mirror the schema: external_message_id/external_id are VARCHAR(255) columns;
    // text has no DB-level cap (content is TEXT) but is bounded here at the application
    // boundary — same "never rely on the DB alone" reasoning used throughout this codebase.
    public record InboundMessageRequest(
        @NotBlank String channelIdentityId,
        @NotBlank @Size(max = 255) String externalMessageId,
        @NotBlank @Size(max = 255) String from,
        @Size(max = 16_000) String text,
        @Size(max = 3) java.util.List<InboundAttachmentRequest> attachments,
        @Size(max = 40) String sentAt
    ) { }

    public record InboundAttachmentRequest(@Size(max = 255) String filename, String contentType, String contentBase64) { }

    public record InboundMessageResponse(boolean duplicate) { }
}
