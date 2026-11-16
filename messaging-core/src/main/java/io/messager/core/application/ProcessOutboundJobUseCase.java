package io.messager.core.application;

import io.messager.core.domain.*;
import java.time.Duration;

// The worker's job body: claims one outbound job, sends the message through the right channel
// adapter, and finalizes both the OutboundMessage and the job. A lost claim is not an error
// (another worker got it,
// or it wasn't claimable yet); a terminal failure marks both the message and job FAILED/DEAD;
// a transient failure only touches the job (RETRY), leaving the message QUEUED so a later
// attempt can still complete it.
public class ProcessOutboundJobUseCase {
    private static final Duration LEASE_DURATION = Duration.ofMinutes(2);

    private final OutboundJobRepository jobs;
    private final OutboundMessageRepository messages;
    private final ConversationRepository conversations;
    private final ContactRepository contacts;
    private final ChannelIdentityRepository channels;
    private final ChannelAdapterRegistry adapters;
    private final String workerId;
    private OperationalEvents events = OperationalEvents.NOOP;
    private OutboundRichContentRepository richContent;

    public ProcessOutboundJobUseCase(OutboundJobRepository jobs, OutboundMessageRepository messages,
                                      ConversationRepository conversations, ContactRepository contacts,
                                      ChannelIdentityRepository channels, ChannelAdapterRegistry adapters, String workerId) {
        this.jobs = jobs;
        this.messages = messages;
        this.conversations = conversations;
        this.contacts = contacts;
        this.channels = channels;
        this.adapters = adapters;
        this.workerId = workerId;
    }

    public ProcessOutboundJobUseCase withEvents(OperationalEvents events) { this.events = events; return this; }

    public ProcessOutboundJobUseCase withRichContent(OutboundRichContentRepository richContent) { this.richContent = richContent; return this; }

    public void process(OutboundMessageId jobId) {
        var claimed = jobs.claim(jobId, workerId, LEASE_DURATION);
        if (claimed.isEmpty()) return;
        jobs.markRunning(jobId);

        OutboundMessage message = messages.findById(jobId).orElse(null);
        if (message == null) {
            jobs.markFailed(jobId, "outbound message not found");
            return;
        }
        // Idempotency guard: a redelivered/retried job whose message already reached a
        // terminal state (e.g. crash between "sidecar accepted it" and "job marked DONE")
        // must not be resent — the message id doubles as the sidecar's own idempotency
        // reference (see ChannelAdapter.sendMessage).
        if (message.status() == OutboundStatus.SENT || message.status() == OutboundStatus.DELIVERED) {
            jobs.markDone(jobId);
            return;
        }
        if (message.status() == OutboundStatus.FAILED) {
            jobs.markFailed(jobId, "message already terminally failed");
            return;
        }

        Conversation conversation = conversations.findById(message.conversationId()).orElse(null);
        Contact contact = conversation == null ? null : contacts.findById(conversation.contactId()).orElse(null);
        ChannelIdentity channel = conversation == null ? null : channels.findById(conversation.channelIdentityId()).orElse(null);
        if (conversation == null || contact == null || channel == null) {
            messages.update(message.failed());
            jobs.markFailed(jobId, "conversation/contact/channel not found");
            return;
        }
        // The channel may disconnect after the API accepted the message but before this
        // queued job is claimed. Do not send through an identity that is no longer connected.
        if (channel.status() != ChannelStatus.CONNECTED) {
            JobStatus outcome = jobs.retryOrDead(jobId, "channel is not connected");
            if (outcome == JobStatus.DEAD) messages.update(message.failed());
            return;
        }

        try {
            OutboundRichContent rich = richContent == null ? OutboundRichContent.NONE
                : richContent.find(message.id()).orElse(OutboundRichContent.NONE);
            String externalMessageId = adapters.get(channel.channelType()).sendMessage(channel.id(), contact.externalId(), message.content(), rich);
            messages.update(message.sent(externalMessageId));
            jobs.markDone(jobId);
            events.messageSent(channel.channelType().name());
        } catch (RuntimeException exception) {
            JobStatus outcome = jobs.retryOrDead(jobId, exception.getMessage());
            if (outcome == JobStatus.DEAD) {
                messages.update(message.failed());
                events.messageFailed(channel.channelType().name());
            }
            // RETRY: message stays QUEUED, a later poll will try again.
        }
    }
}
