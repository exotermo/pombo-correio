package io.messager.core.infrastructure.whatsapp;

import io.messager.core.application.ChannelAdapter;
import io.messager.core.domain.ChannelIdentityId;
import io.messager.core.domain.ChannelType;
import io.messager.core.infrastructure.security.WhatsAppProperties;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
@Profile("!mock-whatsapp")
public class SidecarWhatsAppAdapter implements ChannelAdapter {
    private final RestClient client;
    private final String baseUrl;
    public SidecarWhatsAppAdapter(WhatsAppProperties properties) {
        if (properties.sidecar() == null || properties.sidecar().baseUrl() == null || properties.sidecar().baseUrl().isBlank() || properties.internalToken() == null || properties.internalToken().isBlank())
            throw new IllegalStateException("WhatsApp sidecar URL and internal token are required outside mock-whatsapp");
        this.baseUrl = properties.sidecar().baseUrl();
        this.client = RestClient.builder().baseUrl(properties.sidecar().baseUrl()).defaultHeader("X-Internal-Token", properties.internalToken()).build();
    }
    /** Cheap liveness probe of the sidecar's public /health (1s timeout), used only by health checks. */
    public boolean reachable() {
        try {
            var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create(baseUrl.replaceAll("/+$", "") + "/health")).timeout(java.time.Duration.ofSeconds(1)).GET().build();
            var response = java.net.http.HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(1)).build().send(request, java.net.http.HttpResponse.BodyHandlers.discarding());
            return response.statusCode() / 100 == 2;
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            return false;
        }
    }
    @Override public ChannelType channelType() { return ChannelType.WHATSAPP; }
    @Override public PairingInfo startPairing(ChannelIdentityId id) {
        client.post().uri("/sessions/{id}/start", id.value()).retrieve().toBodilessEntity();
        return pairingInfo(id);
    }
    @Override public PairingInfo pairingInfo(ChannelIdentityId id) {
        Map<?, ?> status = client.get().uri("/sessions/{id}/status", id.value()).retrieve().body(Map.class);
        if (status == null) return null;
        return new PairingInfo((String) status.get("qrCode"), null);
    }

    @Override public String sendMessage(ChannelIdentityId id, String to, String text) {
        Map<?, ?> response;
        try {
            response = client.post().uri("/sessions/{id}/messages", id.value())
                .body(Map.of("to", to, "text", text)).retrieve().body(Map.class);
        } catch (RuntimeException exception) {
            throw new SendFailedException("failed to reach WhatsApp sidecar", exception);
        }
        if (response == null || !(response.get("externalMessageId") instanceof String externalMessageId)) {
            throw new SendFailedException("sidecar returned no externalMessageId");
        }
        return externalMessageId;
    }
}
