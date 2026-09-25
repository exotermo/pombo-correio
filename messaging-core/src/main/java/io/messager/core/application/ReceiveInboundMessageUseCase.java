package io.messager.core.application;

import io.messager.core.domain.*;

// Entry point for every inbound message delivered by a channel adapter's webhook (today only
// the WhatsApp sidecar). Deliberately does nothing beyond persisting the message durably and
// idempotently — no LLM call, no tool execution, no automation. That comes in a later slice,
// reading from what this use case writes.
public class ReceiveInboundMessageUseCase {
    private final ChannelIdentityRepository channels;
    private final ContactRepository contacts;
    private final ConversationRepository conversations;
    private final InboundMessageRepository inboundMessages;
    private final CallbackEventPublisher callbackEvents;
    private final ContactScopeRepository scopes;
    private OperationalEvents events = OperationalEvents.NOOP;

    public ReceiveInboundMessageUseCase(ChannelIdentityRepository channels, ContactRepository contacts,
                                         ConversationRepository conversations, InboundMessageRepository inboundMessages,
                                         CallbackEventPublisher callbackEvents, ContactScopeRepository scopes) {
        this.channels = channels;
        this.contacts = contacts;
        this.conversations = conversations;
        this.inboundMessages = inboundMessages;
        this.callbackEvents = callbackEvents;
        this.scopes = scopes;
    }

    public ReceiveInboundMessageUseCase withEvents(OperationalEvents events) { this.events = events; return this; }

    public Result receive(ChannelIdentityId channelIdentityId, String externalMessageId, String senderExternalId, String content) {
        return receive(channelIdentityId,externalMessageId,senderExternalId,content,true);
    }

    public Result receive(ChannelIdentityId channelIdentityId, String externalMessageId, String senderExternalId,
                          String content, boolean publishCallbacks) {
        ChannelIdentity channel = channels.findById(channelIdentityId).orElseThrow(ChannelNotFoundException::new);
        if (channel.status() != ChannelStatus.CONNECTED) {
            throw new ChannelNotConnectedException(channel.status());
        }

        Contact contact = contacts.findOrCreate(channel.tenantId(), channel.channelType(), senderExternalId);
        Conversation conversation = conversations.findOrCreate(channel.tenantId(), channel.id(), contact.id());
        InboundMessageRepository.InsertResult result = inboundMessages.insertIfAbsent(
            InboundMessage.receive(conversation.id(), externalMessageId, content));

        if (result.inserted()) events.messageReceived(channel.channelType().name());

        // Only a genuinely fresh message from an allowed contact fires a callback — a
        // redelivered duplicate must not notify the tenant twice for the same event, and a
        // contact the tenant hasn't allowed yet (W8) is persisted for audit but stays silent
        // until the tenant opts in via POST /api/v1/contacts/{id}/allow.
        if (publishCallbacks && result.inserted() && contact.allowed() && scopes.find(contact.id(), channel.tenantId()).contains(ContactScope.AUTOMATION_INBOUND)) {
            callbackEvents.publishInboundMessage(channel, contact, result.message());
        }

        return new Result(true, !result.inserted(), result.message());
    }

    public record Result(boolean accepted, boolean duplicate, InboundMessage message) { }

    public static class ChannelNotFoundException extends RuntimeException {
        public ChannelNotFoundException() { super("channel not found"); }
    }

    public static class ChannelTypeMismatchException extends RuntimeException {
        public ChannelTypeMismatchException(ChannelType actual) { super("channel is not a WhatsApp channel: " + actual); }
    }

    public static class ChannelNotConnectedException extends RuntimeException {
        public ChannelNotConnectedException(ChannelStatus status) { super("channel is not connected: " + status); }
    }
}
