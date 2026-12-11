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
    @Override public PairingInfo repairPairing(ChannelIdentityId id, String expectedExternalRef) {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("expectedPhoneNumber", expectedExternalRef);
        // explicit JSON: see sendMessage below (jackson-dataformat-xml would otherwise win)
        client.post().uri("/sessions/{id}/repair", id.value()).contentType(org.springframework.http.MediaType.APPLICATION_JSON)
            .body(body).retrieve().toBodilessEntity();
        return pairingInfo(id);
    }
    @Override public PairingInfo pairingInfo(ChannelIdentityId id) {
        Map<?, ?> status = client.get().uri("/sessions/{id}/status", id.value()).retrieve().body(Map.class);
        if (status == null) return null;
        return new PairingInfo((String) status.get("qrCode"), null);
    }

    @Override public String sendMessage(ChannelIdentityId id, String to, String text) {
        return sendMessage(id, to, text, io.messager.core.domain.OutboundRichContent.NONE);
    }

    /**
     * Text, or documents (the text as the caption of the first). Content-Type is explicit: the Twilio SDK brings
     * jackson-dataformat-xml, and a bare RestClient would serialize the Map as XML, which the sidecar rejects (400).
     */
    @Override public String sendMessage(ChannelIdentityId id, String to, String text, io.messager.core.domain.OutboundRichContent rich) {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("to", to);
        body.put("text", text);
        if (rich != null && !rich.attachments().isEmpty()) {
            body.put("attachments", rich.attachments().stream().map(a -> Map.of(
                "filename", a.filename(), "mimetype", a.contentType(),
                "contentBase64", java.util.Base64.getEncoder().encodeToString(a.content()))).toList());
        }
        Map<?, ?> response;
        try {
            response = client.post().uri("/sessions/{id}/messages", id.value())
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .body(body).retrieve().body(Map.class);
        } catch (org.springframework.web.client.RestClientResponseException exception) {
            // keep the cause: the sidecar's {"error": "..."} says why (session not connected, bad request, ...)
            throw new SendFailedException("WhatsApp sidecar answered HTTP " + exception.getStatusCode().value()
                + sidecarError(exception.getResponseBodyAsString()), exception);
        } catch (RuntimeException exception) {
            throw new SendFailedException("failed to reach WhatsApp sidecar (" + exception.getClass().getSimpleName() + ")", exception);
        }
        if (response == null || !(response.get("externalMessageId") instanceof String externalMessageId)) {
            throw new SendFailedException("sidecar returned no externalMessageId");
        }
        return externalMessageId;
    }

    @Override public void editMessage(ChannelIdentityId id, String to, String externalMessageId, String text) {
        postAction(id, externalMessageId, "edit", Map.of("to", to, "text", text));
    }

    @Override public void deleteMessage(ChannelIdentityId id, String to, String externalMessageId) {
        postAction(id, externalMessageId, "delete", Map.of("to", to));
    }

    private void postAction(ChannelIdentityId id, String externalMessageId, String action, Map<String, Object> body) {
        try {
            client.post().uri("/sessions/{id}/messages/{wa}/" + action, id.value(), externalMessageId)
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .body(body).retrieve().toBodilessEntity();
        } catch (org.springframework.web.client.RestClientResponseException exception) {
            throw new SendFailedException("WhatsApp sidecar answered HTTP " + exception.getStatusCode().value()
                + sidecarError(exception.getResponseBodyAsString()), exception);
        } catch (RuntimeException exception) {
            throw new SendFailedException("failed to reach WhatsApp sidecar (" + exception.getClass().getSimpleName() + ")", exception);
        }
    }

    /** ": <error>" from the sidecar's JSON body, trimmed; empty when there is none. */
    static String sidecarError(String body) {
        if (body == null || body.isBlank()) return "";
        try {
            String error = new com.fasterxml.jackson.databind.ObjectMapper().readTree(body).path("error").asText("");
            if (error.isBlank()) return "";
            error = error.replaceAll("[\\p{Cntrl}]", " ");
            return ": " + (error.length() > 200 ? error.substring(0, 200) : error);
        } catch (Exception e) {
            return "";
        }
    }
}
