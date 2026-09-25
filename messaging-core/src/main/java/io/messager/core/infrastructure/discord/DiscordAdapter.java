package io.messager.core.infrastructure.discord;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.messager.core.application.ChannelAdapter;
import io.messager.core.application.ChannelCredentialRepository;
import io.messager.core.application.ChannelIdentityRepository;
import io.messager.core.application.ReceiveInboundMessageUseCase;
import io.messager.core.domain.ChannelIdentityId;
import io.messager.core.domain.ChannelStatus;
import io.messager.core.domain.ChannelType;
import jakarta.annotation.PreDestroy;
import java.util.EnumSet;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.requests.GatewayIntent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class DiscordAdapter implements ChannelAdapter {
    private static final Logger log=LoggerFactory.getLogger(DiscordAdapter.class);
    private final ChannelCredentialRepository credentials;
    private final ChannelIdentityRepository channels;
    private final ReceiveInboundMessageUseCase inbound;
    private final ObjectMapper json;
    private final DiscordSessionFactory sessionFactory;
    private final Map<ChannelIdentityId,JDA> sessions=new ConcurrentHashMap<>();

    @Autowired public DiscordAdapter(ChannelCredentialRepository credentials,ChannelIdentityRepository channels,
                          ReceiveInboundMessageUseCase inbound,ObjectMapper json) {
        this(credentials,channels,inbound,json,(token,listener) ->
            JDABuilder.createLight(token,EnumSet.of(GatewayIntent.GUILD_MESSAGES,GatewayIntent.MESSAGE_CONTENT))
                .addEventListeners(listener).build());
    }
    DiscordAdapter(ChannelCredentialRepository credentials,ChannelIdentityRepository channels,
                   ReceiveInboundMessageUseCase inbound,ObjectMapper json,DiscordSessionFactory sessionFactory) {
        this.credentials=credentials; this.channels=channels; this.inbound=inbound; this.json=json;
        this.sessionFactory=sessionFactory;
    }
    @Override public ChannelType channelType() { return ChannelType.DISCORD; }
    @Override public PairingInfo startPairing(ChannelIdentityId id) { connect(id); return new PairingInfo(null,null); }
    @Override public String connectedExternalRef(ChannelIdentityId id) {
        var config=config(id);
        return config.guildId()+":"+config.channelId();
    }
    @Override public String sendMessage(ChannelIdentityId id,String to,String text) {
        try {
            Config config=config(id);
            if (!config.channelId().equals(to)) throw new SendFailedException("Discord destination is not the configured channel");
            JDA session=connect(id);
            TextChannel channel=session.getTextChannelById(config.channelId());
            if(channel==null) throw new SendFailedException("Discord channel unavailable");
            return channel.sendMessage(text).timeout(15,TimeUnit.SECONDS).complete().getId();
        } catch (SendFailedException exception) { throw exception; }
        catch (RuntimeException exception) { throw new SendFailedException("Discord send failed"); }
    }
    @Scheduled(fixedDelayString="${messaging.discord.reconnect-interval-ms:30000}")
    public void reconnect() {
        for(var channel:channels.findByChannelType(ChannelType.DISCORD)) {
            JDA existing=sessions.get(channel.id());
            if(channel.status()!=ChannelStatus.CONNECTED || (existing!=null && !terminal(existing))) continue;
            try { connect(channel.id()); }
            catch(RuntimeException exception) { log.warn("Discord reconnect failed for channel {}: {}",channel.id().value(),exception.getClass().getSimpleName()); }
        }
    }
    private synchronized JDA connect(ChannelIdentityId id) {
        JDA existing=sessions.get(id);
        if(existing!=null && !terminal(existing)) return existing;
        if(existing!=null) { existing.shutdownNow(); sessions.remove(id); }
        Config config=config(id);
        JDA session=null;
        CompletableFuture<Void> ready=null;
        try {
            session=sessionFactory.open(config.botToken(),new Listener(id,config));
            JDA starting=session;
            ready=CompletableFuture.runAsync(() -> {
                try { starting.awaitReady(); }
                catch(InterruptedException exception) { Thread.currentThread().interrupt(); throw new IllegalStateException("Discord connection interrupted"); }
            });
            ready.get(25,TimeUnit.SECONDS);
            if(session.getGuildById(config.guildId())==null || session.getTextChannelById(config.channelId())==null)
                throw new IllegalArgumentException("bot cannot access configured Discord guild/channel");
            sessions.put(id,session);
            return session;
        } catch(Exception exception) {
            if(ready!=null) ready.cancel(true);
            if(session!=null) session.shutdownNow();
            // JDA exceptions may embed the bot token; never propagate their messages.
            throw new DiscordUnavailableException();
        }
    }
    private Config config(ChannelIdentityId id) {
        try { return json.readValue(credentials.find(id).orElseThrow(),Config.class); }
        catch(Exception exception) { throw new DiscordUnavailableException(); }
    }
    private static boolean terminal(JDA session) {
        return session.getStatus()==JDA.Status.SHUTDOWN || session.getStatus()==JDA.Status.SHUTTING_DOWN ||
            session.getStatus()==JDA.Status.FAILED_TO_LOGIN;
    }
    @PreDestroy public void close() { sessions.values().forEach(JDA::shutdownNow); sessions.clear(); }
    void handleInboundMessage(ChannelIdentityId id,Config config,boolean bot,boolean webhook,
                              String guildId,String channelId,String authorId,String messageId,String content) {
        if(bot || webhook || !config.guildId().equals(guildId) || !config.channelId().equals(channelId) ||
           authorId==null || messageId==null || content==null || content.isBlank() || content.length()>16000) return;
        try { inbound.receive(id,messageId,authorId,content); }
        catch(RuntimeException exception) { log.warn("Discord inbound failed for channel {}: {}",id.value(),exception.getClass().getSimpleName()); }
    }
    private final class Listener extends ListenerAdapter {
        private final ChannelIdentityId id;
        private final Config config;
        private Listener(ChannelIdentityId id,Config config) { this.id=id; this.config=config; }
        @Override public void onMessageReceived(MessageReceivedEvent event) {
            if(!event.isFromGuild()) return;
            handleInboundMessage(id,config,event.getAuthor().isBot(),event.getMessage().isWebhookMessage(),
                event.getGuild().getId(),event.getChannel().getId(),event.getAuthor().getId(),
                event.getMessageId(),event.getMessage().getContentRaw());
        }
    }
    record Config(String botToken,String guildId,String channelId) {
        @Override public String toString() { return "Config[botToken=REDACTED,guildId="+guildId+",channelId="+channelId+"]"; }
    }
    @FunctionalInterface interface DiscordSessionFactory { JDA open(String token,ListenerAdapter listener); }
    public static class DiscordUnavailableException extends RuntimeException { }
}
