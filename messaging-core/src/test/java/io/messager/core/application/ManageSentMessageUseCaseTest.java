package io.messager.core.application;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import io.messager.core.domain.*;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ManageSentMessageUseCaseTest {
    private final OutboundMessageRepository messages = mock(OutboundMessageRepository.class);
    private final ConversationRepository conversations = mock(ConversationRepository.class);
    private final ContactRepository contacts = mock(ContactRepository.class);
    private final ChannelIdentityRepository channels = mock(ChannelIdentityRepository.class);
    private final ChannelAdapter whatsapp = mock(ChannelAdapter.class);
    private final Instant agora = Instant.parse("2026-11-10T18:00:00Z");
    private final TenantId tenant = TenantId.newId();
    private ManageSentMessageUseCase useCase;
    private ChannelIdentity channel;
    private Conversation conversation;

    @BeforeEach
    void setUp() {
        when(whatsapp.channelType()).thenReturn(ChannelType.WHATSAPP);
        useCase = new ManageSentMessageUseCase(messages, conversations, contacts, channels, new ChannelAdapterRegistry(List.of(whatsapp)),
            Clock.fixed(agora, ZoneOffset.UTC));
        channel = ChannelIdentity.pendingPairing(tenant, ChannelType.WHATSAPP).connected("5541@s.whatsapp.net");
        Contact contact = Contact.create(tenant, ChannelType.WHATSAPP, "554188601100");
        conversation = Conversation.open(tenant, channel.id(), contact.id());
        when(conversations.findById(conversation.id())).thenReturn(Optional.of(conversation));
        when(channels.findById(channel.id())).thenReturn(Optional.of(channel));
        when(contacts.findById(contact.id())).thenReturn(Optional.of(contact));
        when(messages.update(any())).thenAnswer(i -> i.getArgument(0));
    }

    private OutboundMessage enviada(Instant quando) {
        var m = new OutboundMessage(OutboundMessageId.newId(), conversation.id(), "⏳ 10%", OutboundStatus.SENT, "3EB0ABC", null, quando, quando, 1);
        when(messages.findByIdForTenant(m.id(), tenant)).thenReturn(Optional.of(m));
        return m;
    }

    @Test
    void editaNoCanalEGuardaOTextoNovo() {
        var m = enviada(agora.minusSeconds(60));
        var r = useCase.edit(tenant, m.id(), "⏳ 50%");
        verify(whatsapp).editMessage(channel.id(), "554188601100", "3EB0ABC", "⏳ 50%");
        assertEquals("⏳ 50%", r.content());
    }

    @Test
    void depoisDe15MinutosNaoEdita() {
        var m = enviada(agora.minusSeconds(16 * 60));
        var e = assertThrows(ApiProblem.class, () -> useCase.edit(tenant, m.id(), "x"));
        assertEquals("edit_window_closed", e.code());
        verify(whatsapp, never()).editMessage(any(), any(), any(), any());
        assertDoesNotThrow(() -> useCase.delete(tenant, m.id()));   // apagar ainda pode (48 h)
        verify(whatsapp).deleteMessage(channel.id(), "554188601100", "3EB0ABC");
    }

    @Test
    void naFilaPedeParaTentarDeNovo() {
        var m = OutboundMessage.pending(conversation.id(), "oi").queued();
        when(messages.findByIdForTenant(m.id(), tenant)).thenReturn(Optional.of(m));
        assertEquals("not_sent_yet", assertThrows(ApiProblem.class, () -> useCase.edit(tenant, m.id(), "x")).code());
        assertEquals("not_sent_yet", assertThrows(ApiProblem.class, () -> useCase.delete(tenant, m.id())).code());
    }

    @Test
    void outroTenantEhNaoEncontrado() {
        var m = enviada(agora);
        assertEquals("not_found", assertThrows(ApiProblem.class, () -> useCase.edit(TenantId.newId(), m.id(), "x")).code());
    }

    @Test
    void falhaDoCanalViraErroClaro() {
        var m = enviada(agora);
        doThrow(new ChannelAdapter.SendFailedException("WhatsApp sidecar answered HTTP 502: session x is not connected"))
            .when(whatsapp).deleteMessage(any(), any(), any());
        assertEquals("channel_error", assertThrows(ApiProblem.class, () -> useCase.delete(tenant, m.id())).code());
    }
}
