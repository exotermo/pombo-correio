package io.messager.core.api;

import io.messager.core.application.ApiProblem;
import io.messager.core.application.InboundMessageRepository;
import io.messager.core.application.OutboundMessageRepository;
import io.messager.core.application.SendMessageUseCase;
import io.messager.core.domain.OutboundRichContent;
import io.messager.core.domain.ChannelIdentityId;
import io.messager.core.domain.OutboundMessage;
import io.messager.core.domain.OutboundMessageId;
import io.messager.core.domain.TenantId;
import io.messager.core.infrastructure.security.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/messages")
public class MessageController {
    private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("^[A-Za-z0-9._:-]{1,255}$");
    private final SendMessageUseCase sendMessage;
    private final OutboundMessageRepository outboundMessages;
    private final InboundMessageRepository inboundMessages;
    private final AuditRecorder audit;
    private io.messager.core.application.ManageSentMessageUseCase manageSent;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setManageSent(io.messager.core.application.ManageSentMessageUseCase manageSent) { this.manageSent = manageSent; }

    public MessageController(SendMessageUseCase sendMessage, OutboundMessageRepository outboundMessages, InboundMessageRepository inboundMessages, AuditRecorder audit) {
        this.sendMessage = sendMessage;
        this.outboundMessages = outboundMessages;
        this.inboundMessages = inboundMessages;
        this.audit = audit;
    }

    // Async: do the minimum work to durably record "this message should be sent" and return fast — the actual
    // send happens later, in OutboundWorker. Poll GET /api/v1/messages/{id} for the outcome.
    @PostMapping
    @Operation(summary = "Queue outbound message",
        description = "Requires messages:send. Body: {\"channelIdentityId\":\"UUID\",\"to\":\"5511999999999\",\"text\":\"oi\"}. Send an Idempotency-Key header (same key + same text returns the original message with Idempotency-Replayed: true; the legacy body field clientMessageId is equivalent). Integration tokens may only message contacts the tenant has allowed. Delivery is asynchronous; poll the returned id.")
    @ApiResponses({
        @ApiResponse(responseCode = "202", description = "Message queued", content = @Content(examples = @ExampleObject(value = "{\"id\":\"6f1c…\",\"status\":\"QUEUED\",\"externalMessageId\":null}"))),
        @ApiResponse(responseCode = "400", description = "validation_error (also: Idempotency-Key and clientMessageId disagree)", content = @Content),
        @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content), @ApiResponse(responseCode = "403", description = "forbidden (missing messages:send)", content = @Content),
        @ApiResponse(responseCode = "404", description = "channel_not_found", content = @Content),
        @ApiResponse(responseCode = "409", description = "channel_not_connected or concurrent_modification", content = @Content),
        @ApiResponse(responseCode = "422", description = "contact_not_allowed or idempotency_key_reuse", content = @Content),
        @ApiResponse(responseCode = "429", description = "rate_limit_exceeded / rate_limited (Retry-After header)", content = @Content)})
    public ResponseEntity<MessageResponse> send(@Valid @RequestBody SendMessageRequest request, @AuthenticationPrincipal Jwt jwt,
                                                @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        TenantId tenantId = TokenClaims.tenant(jwt);
        String key = resolveKey(idempotencyKey, request.clientMessageId());
        OutboundRichContent rich = request.rich();
        var result = sendMessage.sendIdempotent(tenantId, new ChannelIdentityId(request.channelIdentityId()), request.to(), request.text(), key,
            Permissions.isIntegration(jwt), rich);
        if (!result.replayed())
            audit.record(jwt, "MESSAGE_SEND_REQUESTED", "MESSAGE", result.message().id().value(), "Outbound message queued on channel " + request.channelIdentityId()
                + " (" + request.text().length() + " chars" + (rich.isEmpty() ? "" : ", rich: subject=" + (rich.subject() != null)
                + " html=" + (rich.html() != null) + " files=" + rich.attachments().size()) + ")");
        var response = ResponseEntity.status(HttpStatus.ACCEPTED);
        if (result.replayed()) response.header("Idempotency-Replayed", "true");
        return response.body(MessageResponse.from(result.message()));
    }

    @GetMapping("/inbound")
    @Operation(summary = "List received messages", description = "Requires messages:read. Newest first, tenant-scoped, paginated (page, size<=100). Filters: channelId, contactId, since (ISO-8601). The message text is sensitive: do not log it.")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "Inbound messages"), @ApiResponse(responseCode = "400", description = "validation_error", content = @Content),
        @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content), @ApiResponse(responseCode = "403", description = "forbidden", content = @Content),
        @ApiResponse(responseCode = "429", description = "rate_limited", content = @Content)})
    public ResponseEntity<List<InboundResponse>> inbound(@AuthenticationPrincipal Jwt jwt, @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size,
                                                         @RequestParam(required = false) UUID channelId, @RequestParam(required = false) UUID contactId, @RequestParam(required = false) String since) {
        Paging paging = Paging.simple(page, size);
        Instant from = null;
        if (since != null && !since.isBlank()) {
            try { from = Instant.parse(since.trim()); } catch (DateTimeParseException e) { throw new ApiProblem(HttpStatus.BAD_REQUEST, "validation_error", "since must be an ISO-8601 instant"); }
        }
        var found = inboundMessages.search(TokenClaims.tenant(jwt), channelId, contactId, from, paging.page(), paging.size());
        return paging.respond(found.items().stream().map(InboundResponse::from).toList(), found.total());
    }

    @GetMapping("/{messageId}")
    @Operation(summary = "Get outbound message", description = "Requires messages:read. Reads queued, sent, or failed state by message id.")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "Message state"), @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content),
        @ApiResponse(responseCode = "403", description = "forbidden", content = @Content), @ApiResponse(responseCode = "404", description = "not_found (also for other tenants' ids)", content = @Content)})
    public MessageResponse get(@PathVariable UUID messageId, @AuthenticationPrincipal Jwt jwt) {
        TenantId tenantId = TokenClaims.tenant(jwt);
        OutboundMessage message = outboundMessages.findByIdForTenant(new OutboundMessageId(messageId), tenantId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "message not found"));
        return MessageResponse.from(message);
    }

    @PatchMapping("/{messageId}")
    @Operation(summary = "Edit a sent message", description = "Requires messages:send. Body: {\"text\":\"novo texto\"}. WhatsApp only, up to 15 minutes after it was sent. 409 not_sent_yet while still queued (retry shortly), edit_window_closed after the window.")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "Edited"), @ApiResponse(responseCode = "404", description = "not_found", content = @Content),
        @ApiResponse(responseCode = "409", description = "not_sent_yet / not_sent / edit_window_closed", content = @Content),
        @ApiResponse(responseCode = "422", description = "not_supported (channel)", content = @Content), @ApiResponse(responseCode = "502", description = "channel_error", content = @Content)})
    public MessageResponse edit(@PathVariable UUID messageId, @Valid @RequestBody EditMessageRequest request, @AuthenticationPrincipal Jwt jwt) {
        var edited = manageSent.edit(TokenClaims.tenant(jwt), new OutboundMessageId(messageId), request.text());
        audit.record(jwt, "MESSAGE_EDITED", "MESSAGE", messageId, "Outbound message edited (" + request.text().length() + " chars)");
        return MessageResponse.from(edited);
    }

    @DeleteMapping("/{messageId}")
    @Operation(summary = "Delete a sent message for everyone", description = "Requires messages:send. WhatsApp only, up to 48 hours after it was sent (the chat keeps a 'message deleted' mark). 409 not_sent_yet while still queued.")
    @ApiResponses({@ApiResponse(responseCode = "204", description = "Deleted"), @ApiResponse(responseCode = "404", description = "not_found", content = @Content),
        @ApiResponse(responseCode = "409", description = "not_sent_yet / not_sent / delete_window_closed", content = @Content),
        @ApiResponse(responseCode = "422", description = "not_supported (channel)", content = @Content), @ApiResponse(responseCode = "502", description = "channel_error", content = @Content)})
    public ResponseEntity<Void> delete(@PathVariable UUID messageId, @AuthenticationPrincipal Jwt jwt) {
        manageSent.delete(TokenClaims.tenant(jwt), new OutboundMessageId(messageId));
        audit.record(jwt, "MESSAGE_DELETED", "MESSAGE", messageId, "Outbound message deleted for everyone");
        return ResponseEntity.noContent().build();
    }

    public record EditMessageRequest(@NotBlank @Size(max = 4096) String text) { }

    private static String resolveKey(String header, String bodyKey) {
        String headerKey = header == null || header.isBlank() ? null : header.trim();
        if (headerKey != null && !IDEMPOTENCY_KEY.matcher(headerKey).matches())
            throw new ApiProblem(HttpStatus.BAD_REQUEST, "validation_error", "Idempotency-Key must be 1-255 chars of A-Z a-z 0-9 . _ : -");
        if (headerKey != null && bodyKey != null && !headerKey.equals(bodyKey))
            throw new ApiProblem(HttpStatus.BAD_REQUEST, "validation_error", "Idempotency-Key and clientMessageId must match when both are sent");
        return headerKey != null ? headerKey : bodyKey;
    }

    public record SendMessageRequest(@NotNull UUID channelIdentityId, @NotBlank @Size(max = 255) String to,
                                      @NotBlank @Size(max = 16_000) String text,
                                      @Size(max = 255) String clientMessageId,
                                      @Size(max = 998) String subject,
                                      @Size(max = 500_000) String html,
                                      @Size(max = OutboundRichContent.MAX_ATTACHMENTS) List<@Valid AttachmentRequest> attachments) {
        public SendMessageRequest(UUID channelIdentityId, String to, String text, String clientMessageId) {
            this(channelIdentityId, to, text, clientMessageId, null, null, null);
        }

        /** Subject/HTML/files as a domain object. Bad base64, type or size → 400 validation_error. */
        OutboundRichContent rich() {
            List<OutboundRichContent.Attachment> files = new java.util.ArrayList<>();
            if (attachments != null) {
                for (AttachmentRequest a : attachments) {
                    byte[] content;
                    try { content = java.util.Base64.getDecoder().decode(a.contentBase64()); }
                    catch (IllegalArgumentException e) { throw new ApiProblem(HttpStatus.BAD_REQUEST, "validation_error", "attachment contentBase64 is not valid base64"); }
                    try { files.add(new OutboundRichContent.Attachment(a.filename(), a.contentType(), content)); }
                    catch (IllegalArgumentException e) { throw new ApiProblem(HttpStatus.BAD_REQUEST, "validation_error", e.getMessage()); }
                }
            }
            try { return new OutboundRichContent(subject, html, files); }
            catch (IllegalArgumentException e) { throw new ApiProblem(HttpStatus.BAD_REQUEST, "validation_error", e.getMessage()); }
        }
    }

    public record AttachmentRequest(@NotBlank @Size(max = 200) String filename, @NotBlank @Size(max = 100) String contentType,
                                    @NotBlank String contentBase64) { }

    public record MessageResponse(String id, String status, String externalMessageId) {
        static MessageResponse from(OutboundMessage message) {
            return new MessageResponse(message.id().value().toString(), message.status().name(), message.externalMessageId());
        }
    }

    public record InboundResponse(String id, String conversationId, Channel channel, Contact contact, String externalMessageId, String text, Instant receivedAt) {
        public record Channel(String id, String type) { }
        public record Contact(String id, String externalId) { }
        static InboundResponse from(InboundMessageRepository.InboundView v) {
            return new InboundResponse(v.id().toString(), v.conversationId().toString(), new Channel(v.channelId().toString(), v.channelType().name()),
                new Contact(v.contactId().toString(), v.contactExternalId()), v.externalMessageId(), v.text(), v.receivedAt());
        }
    }
}
