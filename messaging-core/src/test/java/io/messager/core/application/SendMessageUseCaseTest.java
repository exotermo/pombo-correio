package io.messager.core.application;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.messager.core.domain.*;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class SendMessageUseCaseTest {
    @Test void rejectsDiscordDestinationOtherThanConfiguredGuildChannelBeforeQueueing() {
        TenantId tenant=TenantId.newId();
        ChannelIdentity channel=ChannelIdentity.pendingPairing(tenant,ChannelType.DISCORD)
            .connected("123456789012345678:223456789012345678");
        ChannelIdentityRepository channels=mock(ChannelIdentityRepository.class);
        ContactRepository contacts=mock(ContactRepository.class);
        ConversationRepository conversations=mock(ConversationRepository.class);
        OutboundMessageRepository messages=mock(OutboundMessageRepository.class);
        OutboundJobRepository jobs=mock(OutboundJobRepository.class);
        when(channels.findByIdForTenant(channel.id(),tenant)).thenReturn(Optional.of(channel));
        var useCase=new SendMessageUseCase(channels,contacts,conversations,messages,jobs,20,100);

        assertThrows(IllegalArgumentException.class,
            () -> useCase.send(tenant,channel.id(),"333333333333333333","hello"));
        verifyNoInteractions(contacts,conversations,messages,jobs);
    }
}
