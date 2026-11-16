package io.messager.core.application;

import io.messager.core.domain.*;
import java.time.Duration;

// The API-facing half of etapa 6.5's async pattern applied to outbound messages: do the
// minimum work to durably record "this message should be sent" and return fast — the actual
// delivery happens later, in ProcessOutboundJobUseCase, run by a worker polling the queue.
public class SendMessageUseCase {
    private static final Duration RATE_LIMIT_WINDOW = Duration.ofMinutes(1);

    private final ChannelIdentityRepository channels;
    private final ContactRepository contacts;
    private final ConversationRepository conversations;
    private final OutboundMessageRepository outboundMessages;
    private final OutboundJobRepository outboundJobs;
    private final int outboundPerMinuteLimit;
    private final int smsOutboundPerHourLimit;
    private final OperationalEvents events;
    private RateLimiter channelLimiter;
    private int channelPerMinute;
    private OutboundRichContentRepository richContent;

    public SendMessageUseCase(ChannelIdentityRepository channels, ContactRepository contacts,
                               ConversationRepository conversations, OutboundMessageRepository outboundMessages,
                               OutboundJobRepository outboundJobs, int outboundPerMinuteLimit,int smsOutboundPerHourLimit) {
        this(channels, contacts, conversations, outboundMessages, outboundJobs, outboundPerMinuteLimit, smsOutboundPerHourLimit, OperationalEvents.NOOP);
    }

    public SendMessageUseCase(ChannelIdentityRepository channels, ContactRepository contacts,
                               ConversationRepository conversations, OutboundMessageRepository outboundMessages,
                               OutboundJobRepository outboundJobs, int outboundPerMinuteLimit,int smsOutboundPerHourLimit, OperationalEvents events) {
        this.events = events;
        this.channels = channels;
        this.contacts = contacts;
        this.conversations = conversations;
        this.outboundMessages = outboundMessages;
        this.outboundJobs = outboundJobs;
        this.outboundPerMinuteLimit = outboundPerMinuteLimit;
        this.smsOutboundPerHourLimit = smsOutboundPerHourLimit;
    }

    public OutboundMessage send(TenantId tenantId, ChannelIdentityId channelIdentityId, String to, String text) {
        return send(tenantId, channelIdentityId, to, text, null);
    }

    // clientMessageId is an optional idempotency key supplied by the caller (e.g. a consumer's
    // own outbound-reply worker, keyed by the original inbound message id): a retried call with
    // the same key returns the message already queued/sent for it instead of creating a duplicate.
    public OutboundMessage send(TenantId tenantId, ChannelIdentityId channelIdentityId, String to, String text, String clientMessageId) {
        return sendIdempotent(tenantId, channelIdentityId, to, text, clientMessageId, false).message();
    }

    /** Enables subject/HTML/attachments (e-mail; documents on WhatsApp). Without it rich content is rejected. */
    public SendMessageUseCase withRichContent(OutboundRichContentRepository richContent) { this.richContent = richContent; return this; }

    /** Adds the shared per-channel limit (across all conversations and callers of a channel). */
    public SendMessageUseCase withChannelLimit(RateLimiter limiter, int perMinute) { this.channelLimiter = limiter; this.channelPerMinute = perMinute; return this; }

    public record SendResult(OutboundMessage message, boolean replayed) { }

    /**
     * Idempotent send. The key is scoped to the tenant; reusing it with different text is rejected (422) instead of
     * silently returning an unrelated message. With {@code requireAllowedContact} (integration tokens) the recipient
     * must already be a known contact the tenant has allowed, so an agent cannot message arbitrary numbers.
     */
    public SendResult sendIdempotent(TenantId tenantId, ChannelIdentityId channelIdentityId, String to, String text, String clientMessageId,
                                     boolean requireAllowedContact) {
        return sendIdempotent(tenantId, channelIdentityId, to, text, clientMessageId, requireAllowedContact, OutboundRichContent.NONE);
    }

    /** Same as above, with an optional subject/HTML/attachments (see {@link OutboundRichContent}). */
    public SendResult sendIdempotent(TenantId tenantId, ChannelIdentityId channelIdentityId, String to, String text, String clientMessageId,
                                     boolean requireAllowedContact, OutboundRichContent rich) {
        OutboundRichContent extra = rich == null ? OutboundRichContent.NONE : rich;
        if (!extra.isEmpty() && richContent == null)
            throw new IllegalArgumentException("subject, html and attachments are not enabled on this server");
        if (clientMessageId != null) {
            var existing = outboundMessages.findByClientMessageId(tenantId, clientMessageId);
            if (existing.isPresent()) {
                String existingHash = richContent == null ? "" : richContent.findHash(existing.get().id()).orElse("");
                String newHash = extra.isEmpty() ? "" : extra.hash();
                if (!existing.get().content().equals(text) || !existingHash.equals(newHash))
                    throw new ApiProblem(org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY, "idempotency_key_reuse", "idempotency key was already used with a different message");
                return new SendResult(existing.get(), true);
            }
        }
        ChannelIdentity channel = channels.findByIdForTenant(channelIdentityId, tenantId)
            .orElseThrow(ChannelNotFoundException::new);
        if (channel.status() != ChannelStatus.CONNECTED) {
            throw new ChannelNotConnectedException(channel.status());
        }
        switch (channel.channelType()) {
            case DISCORD -> {
                if (!to.matches("[0-9]{16,22}") || text.length()>2000 ||
                    channel.externalRef()==null || !channel.externalRef().endsWith(":"+to))
                    throw new IllegalArgumentException("Discord recipient must be the configured channel ID, with at most 2000 characters");
            }
            case EMAIL -> {
                if (!to.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) throw new IllegalArgumentException("invalid email recipient");
            }
            case SMS -> {
                if (!to.matches("\\+[1-9][0-9]{6,14}") || text.length()>1600)
                    throw new IllegalArgumentException("SMS requires E.164 recipient and at most 1600 characters");
            }
            default -> { }
        }
        validateRichFor(channel.channelType(), extra);

        if (requireAllowedContact && contacts.find(tenantId, channel.channelType(), to).filter(Contact::allowed).isEmpty())
            throw new ApiProblem(org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY, "contact_not_allowed", "recipient is not an allowed contact of this tenant");

        Contact contact = contacts.findOrCreate(tenantId, channel.channelType(), to);
        Conversation conversation = conversations.findOrCreate(tenantId, channel.id(), contact.id());

        if (channelLimiter != null && !channelLimiter.tryAcquire("channel:" + channel.id().value(), channelPerMinute, RATE_LIMIT_WINDOW).allowed()) {
            events.rateLimited("channel");
            throw new RateLimitExceededException();
        }

        // Anti-spam (W8): capped per conversation, not globally — a burst to one contact
        // shouldn't be able to starve sends to every other contact of the same tenant.
        if (outboundMessages.countRecentByConversation(conversation.id(), RATE_LIMIT_WINDOW) >= outboundPerMinuteLimit) {
            events.rateLimited("conversation");
            throw new RateLimitExceededException();
        }
        if(channel.channelType()==ChannelType.SMS &&
           outboundMessages.countRecentByChannel(channel.id(),Duration.ofHours(1))>=smsOutboundPerHourLimit) {
            events.rateLimited("channel");
            throw new RateLimitExceededException();
        }

        OutboundMessage message = outboundMessages.insert(OutboundMessage.pending(conversation.id(), text, clientMessageId).queued());
        if (!extra.isEmpty()) richContent.save(message.id(), extra);   // before the job: the worker must find it
        outboundJobs.insert(OutboundJob.pending(message.id()));
        return new SendResult(message, false);
    }

    /** E-mail takes subject, HTML and files; WhatsApp only files (documents); every other channel, none. */
    static void validateRichFor(ChannelType type, OutboundRichContent rich) {
        if (rich.isEmpty()) return;
        boolean subjectOrHtml = (rich.subject() != null && !rich.subject().isBlank()) || (rich.html() != null && !rich.html().isBlank());
        switch (type) {
            case EMAIL -> { }
            case WHATSAPP -> {
                if (subjectOrHtml) throw new IllegalArgumentException("WhatsApp does not take subject or html; send attachments and text only");
            }
            default -> throw new IllegalArgumentException(type + " does not take subject, html or attachments");
        }
    }

    public static class ChannelNotFoundException extends RuntimeException {
        public ChannelNotFoundException() { super("channel not found"); }
    }

    public static class ChannelNotConnectedException extends RuntimeException {
        public ChannelNotConnectedException(ChannelStatus status) { super("channel is not connected: " + status); }
    }

    public static class RateLimitExceededException extends RuntimeException {
        public RateLimitExceededException() { super("outbound rate limit exceeded for this conversation"); }
    }
}
