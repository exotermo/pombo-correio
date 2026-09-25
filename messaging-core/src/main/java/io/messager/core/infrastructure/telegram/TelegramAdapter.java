package io.messager.core.infrastructure.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import io.messager.core.application.ChannelAdapter;
import io.messager.core.application.ChannelCredentialRepository;
import io.messager.core.domain.ChannelIdentityId;
import io.messager.core.domain.ChannelType;
import java.time.Duration;
import java.net.http.HttpClient;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

@Component
public class TelegramAdapter implements ChannelAdapter {
    private final RestClient http;
    private final ChannelCredentialRepository credentials;
    public TelegramAdapter(@Value("${messaging.telegram.api-base-url:https://api.telegram.org}") String baseUrl,
                           ChannelCredentialRepository credentials) {
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
        factory.setReadTimeout(Duration.ofSeconds(15));
        this.http = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
        this.credentials = credentials;
    }
    @Override public ChannelType channelType() { return ChannelType.TELEGRAM; }
    @Override public PairingInfo startPairing(ChannelIdentityId id) {
        // No QR/pairing flow: the UI collects a bot token; connectedExternalRef validates it
        // through getMe once before RegisterChannelUseCase marks the identity connected.
        return new PairingInfo(null, null);
    }
    @Override public String connectedExternalRef(ChannelIdentityId id) {
        JsonNode bot = call(id, "getMe", Map.of()).path("result");
        if (!bot.hasNonNull("id")) throw new IllegalStateException("Telegram bot validation failed");
        return bot.path("id").asText();
    }
    @Override public String sendMessage(ChannelIdentityId id, String to, String text) {
        try {
            JsonNode message = call(id, "sendMessage", Map.of("chat_id", to, "text", text)).path("result");
            if (!message.hasNonNull("message_id")) throw new IllegalStateException("Telegram did not return message_id");
            return message.path("message_id").asText();
        } catch (RuntimeException exception) {
            throw new SendFailedException("Telegram send failed");
        }
    }
    public JsonNode getUpdates(ChannelIdentityId id, long offset) {
        return call(id, "getUpdates", Map.of("offset", offset, "timeout", 0)).path("result");
    }
    private JsonNode call(ChannelIdentityId id, String method, Object body) {
        String token = credentials.find(id).orElseThrow(() -> new IllegalStateException("Telegram credential missing"));
        if (!token.matches("[0-9]+:[A-Za-z0-9_-]{20,}")) throw new InvalidBotTokenException();
        try {
            JsonNode response = http.post().uri("/bot" + token + "/" + method).body(body).retrieve().body(JsonNode.class);
            if (response == null || !response.path("ok").asBoolean(false)) throw new IllegalStateException("Telegram API rejected request");
            return response;
        } catch (RestClientResponseException exception) {
            if (exception.getStatusCode().value()==401 || exception.getStatusCode().value()==403) throw new InvalidBotTokenException();
            throw new TelegramUnavailableException();
        } catch (RuntimeException exception) {
            // HTTP-client exception text can contain the URI, hence the bot token.
            throw new TelegramUnavailableException();
        }
    }
    public static class InvalidBotTokenException extends RuntimeException { }
    public static class TelegramUnavailableException extends RuntimeException { }
}
