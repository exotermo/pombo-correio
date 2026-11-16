package io.messager.core.application;

import io.messager.core.domain.*;
import java.time.Clock;
import java.time.Duration;
import org.springframework.http.HttpStatus;

/**
 * Edit or delete-for-everyone a message the tenant already sent. Only messages that actually left (SENT/DELIVERED, with the
 * channel's own id) can be changed: a queued one answers 409 not_sent_yet and the caller simply tries again a moment later
 * (no race with the outbound worker). WhatsApp only keeps an edit window of ~15 minutes, enforced here so the caller gets a
 * clear 409 instead of WhatsApp silently ignoring it. Other tenants' ids are 404, like GET.
 */
public class ManageSentMessageUseCase {
    public static final Duration EDIT_WINDOW = Duration.ofMinutes(15);
    public static final Duration DELETE_WINDOW = Duration.ofHours(48);

    private final OutboundMessageRepository messages;
    private final ConversationRepository conversations;
    private final ContactRepository contacts;
    private final ChannelIdentityRepository channels;
    private final ChannelAdapterRegistry adapters;
    private final Clock clock;

    public ManageSentMessageUseCase(OutboundMessageRepository messages, ConversationRepository conversations, ContactRepository contacts,
                                    ChannelIdentityRepository channels, ChannelAdapterRegistry adapters, Clock clock) {
        this.messages = messages; this.conversations = conversations; this.contacts = contacts; this.channels = channels;
        this.adapters = adapters; this.clock = clock;
    }

    public OutboundMessage edit(TenantId tenantId, OutboundMessageId id, String text) {
        if (text == null || text.isBlank()) throw new ApiProblem(HttpStatus.BAD_REQUEST, "validation_error", "text is required");
        Target t = target(tenantId, id, EDIT_WINDOW, "edit_window_closed");
        try {
            adapters.get(t.channel().channelType()).editMessage(t.channel().id(), t.to(), t.message().externalMessageId(), text);
        } catch (UnsupportedOperationException e) {
            throw new ApiProblem(HttpStatus.UNPROCESSABLE_ENTITY, "not_supported", "this channel cannot edit messages");
        } catch (ChannelAdapter.SendFailedException e) {
            throw new ApiProblem(HttpStatus.BAD_GATEWAY, "channel_error", e.getMessage());
        }
        try {
            return messages.update(t.message().withContent(text));
        } catch (OutboundMessageRepository.OptimisticLockException e) {
            return t.message();   // the edit went out; the record catches up on the next edit
        }
    }

    public void delete(TenantId tenantId, OutboundMessageId id) {
        Target t = target(tenantId, id, DELETE_WINDOW, "delete_window_closed");
        try {
            adapters.get(t.channel().channelType()).deleteMessage(t.channel().id(), t.to(), t.message().externalMessageId());
        } catch (UnsupportedOperationException e) {
            throw new ApiProblem(HttpStatus.UNPROCESSABLE_ENTITY, "not_supported", "this channel cannot delete messages");
        } catch (ChannelAdapter.SendFailedException e) {
            throw new ApiProblem(HttpStatus.BAD_GATEWAY, "channel_error", e.getMessage());
        }
    }

    private record Target(OutboundMessage message, ChannelIdentity channel, String to) { }

    private Target target(TenantId tenantId, OutboundMessageId id, Duration window, String closedCode) {
        OutboundMessage m = messages.findByIdForTenant(id, tenantId)
            .orElseThrow(() -> new ApiProblem(HttpStatus.NOT_FOUND, "not_found", "message not found"));
        if (m.status() == OutboundStatus.FAILED) throw new ApiProblem(HttpStatus.CONFLICT, "not_sent", "the message was never sent");
        if (m.externalMessageId() == null || m.sentAt() == null)
            throw new ApiProblem(HttpStatus.CONFLICT, "not_sent_yet", "the message is still queued; try again shortly");
        if (m.sentAt().plus(window).isBefore(clock.instant()))
            throw new ApiProblem(HttpStatus.CONFLICT, closedCode, "the channel no longer allows this change");
        Conversation c = conversations.findById(m.conversationId())
            .orElseThrow(() -> new ApiProblem(HttpStatus.NOT_FOUND, "not_found", "message not found"));
        ChannelIdentity channel = channels.findById(c.channelIdentityId())
            .orElseThrow(() -> new ApiProblem(HttpStatus.NOT_FOUND, "not_found", "channel not found"));
        Contact contact = contacts.findById(c.contactId())
            .orElseThrow(() -> new ApiProblem(HttpStatus.NOT_FOUND, "not_found", "contact not found"));
        return new Target(m, channel, contact.externalId());
    }
}
