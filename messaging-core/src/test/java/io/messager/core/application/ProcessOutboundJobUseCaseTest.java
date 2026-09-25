package io.messager.core.application;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import io.messager.core.domain.*;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ProcessOutboundJobUseCaseTest {
    private final OutboundJobRepository jobs=mock(OutboundJobRepository.class);
    private final OutboundMessageRepository messages=mock(OutboundMessageRepository.class);
    private final ConversationRepository conversations=mock(ConversationRepository.class);
    private final ContactRepository contacts=mock(ContactRepository.class);
    private final ChannelIdentityRepository channels=mock(ChannelIdentityRepository.class);
    private final ChannelAdapterRegistry adapters=mock(ChannelAdapterRegistry.class);
    private final ProcessOutboundJobUseCase worker=new ProcessOutboundJobUseCase(
        jobs,messages,conversations,contacts,channels,adapters,"test-worker");

    @Test void retriesWithoutCallingAdapterWhenChannelDisconnectedAfterQueueing() {
        OutboundMessage message=queuedMessageWithDisconnectedChannel();
        when(jobs.retryOrDead(message.id(),"channel is not connected")).thenReturn(JobStatus.RETRY);

        worker.process(message.id());

        verify(jobs).retryOrDead(message.id(),"channel is not connected");
        verifyNoInteractions(adapters);
        verify(messages,never()).update(any());
    }

    @Test void marksMessageFailedWhenDisconnectedChannelExhaustsRetries() {
        OutboundMessage message=queuedMessageWithDisconnectedChannel();
        when(jobs.retryOrDead(message.id(),"channel is not connected")).thenReturn(JobStatus.DEAD);

        worker.process(message.id());

        verify(messages).update(argThat(updated -> updated.id().equals(message.id()) && updated.status()==OutboundStatus.FAILED));
        verifyNoInteractions(adapters);
    }

    private OutboundMessage queuedMessageWithDisconnectedChannel() {
        TenantId tenant=TenantId.newId();
        ChannelIdentity channel=ChannelIdentity.pendingPairing(tenant,ChannelType.WHATSAPP).connected("+15557654321").disconnected();
        Contact contact=Contact.create(tenant,ChannelType.WHATSAPP,"+15551234567");
        Conversation conversation=Conversation.open(tenant,channel.id(),contact.id());
        OutboundMessage message=OutboundMessage.pending(conversation.id(),"hello").queued();
        when(jobs.claim(eq(message.id()),eq("test-worker"),any(Duration.class)))
            .thenReturn(Optional.of(OutboundJob.pending(message.id())));
        when(messages.findById(message.id())).thenReturn(Optional.of(message));
        when(conversations.findById(conversation.id())).thenReturn(Optional.of(conversation));
        when(contacts.findById(contact.id())).thenReturn(Optional.of(contact));
        when(channels.findById(channel.id())).thenReturn(Optional.of(channel));
        return message;
    }
}
