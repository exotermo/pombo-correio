package io.messager.core.infrastructure.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("messaging.whatsapp")
public record WhatsAppProperties(Sidecar sidecar, String internalToken) {
    public record Sidecar(String baseUrl) { }
    @Override public String toString() { return "WhatsAppProperties[sidecar=" + sidecar + ", internalToken=<redacted>]"; }
}
