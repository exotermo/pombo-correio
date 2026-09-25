package io.messager.core.infrastructure.discord;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.messager.core.application.ChannelCredentialRepository;
import io.messager.core.application.ChannelIdentityRepository;
import io.messager.core.application.ReceiveInboundMessageUseCase;
import io.messager.core.domain.ChannelIdentityId;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import org.junit.jupiter.api.Test;

class DiscordAdapterTest {
    private static final String GUILD="123456789012345678", CHANNEL="223456789012345678";
    private final ChannelIdentityId id=new ChannelIdentityId(UUID.randomUUID());
    private final ChannelCredentialRepository credentials=mock(ChannelCredentialRepository.class);
    private final ChannelIdentityRepository channels=mock(ChannelIdentityRepository.class);
    private final ReceiveInboundMessageUseCase inbound=mock(ReceiveInboundMessageUseCase.class);

    @Test void connectsOnlyToConfiguredGuildAndChannelWithoutLeakingToken() throws Exception {
        when(credentials.find(id)).thenReturn(Optional.of("{\"botToken\":\"secret-token\",\"guildId\":\""+GUILD+"\",\"channelId\":\""+CHANNEL+"\"}"));
        JDA session=mock(JDA.class);
        when(session.getGuildById(GUILD)).thenReturn(mock(Guild.class));
        when(session.getTextChannelById(CHANNEL)).thenReturn(mock(TextChannel.class));
        AtomicReference<String> suppliedToken=new AtomicReference<>();
        AtomicReference<ListenerAdapter> listener=new AtomicReference<>();
        DiscordAdapter adapter=new DiscordAdapter(credentials,channels,inbound,new ObjectMapper(),(token,receiver) -> {
            suppliedToken.set(token); listener.set(receiver); return session;
        });

        assertNull(adapter.startPairing(id).qrCode());
        assertEquals("secret-token",suppliedToken.get());
        assertNotNull(listener.get());
        assertEquals(GUILD+":"+CHANNEL,adapter.connectedExternalRef(id));
        assertFalse(new DiscordAdapter.Config("secret-token",GUILD,CHANNEL).toString().contains("secret-token"));
        adapter.close();
        verify(session).shutdownNow();
    }

    @Test void rejectsBotWebhookWrongChannelAndOversizedInbound() {
        DiscordAdapter adapter=new DiscordAdapter(credentials,channels,inbound,new ObjectMapper(),(token,listener) -> mock(JDA.class));
        var config=new DiscordAdapter.Config("secret",GUILD,CHANNEL);
        adapter.handleInboundMessage(id,config,true,false,GUILD,CHANNEL,"author","message","bot");
        adapter.handleInboundMessage(id,config,false,true,GUILD,CHANNEL,"author","message","webhook");
        adapter.handleInboundMessage(id,config,false,false,"wrong",CHANNEL,"author","message","other guild");
        adapter.handleInboundMessage(id,config,false,false,GUILD,"wrong","author","message","other channel");
        adapter.handleInboundMessage(id,config,false,false,GUILD,CHANNEL,"author","message","x".repeat(16001));
        verifyNoInteractions(inbound);

        adapter.handleInboundMessage(id,config,false,false,GUILD,CHANNEL,"author","message","hello");
        verify(inbound).receive(id,"message","author","hello");
    }

    @Test void rejectsOutboundToUnconfiguredChannelBeforeOpeningGateway() {
        when(credentials.find(id)).thenReturn(Optional.of("{\"botToken\":\"secret\",\"guildId\":\""+GUILD+"\",\"channelId\":\""+CHANNEL+"\"}"));
        DiscordAdapter adapter=new DiscordAdapter(credentials,channels,inbound,new ObjectMapper(),(token,listener) -> {
            throw new AssertionError("must not connect");
        });
        assertThrows(io.messager.core.application.ChannelAdapter.SendFailedException.class,
            () -> adapter.sendMessage(id,"333333333333333333","hello"));
    }
}
