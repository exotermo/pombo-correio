package io.messager.core.infrastructure.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("messaging.jwt")
public record JwtProperties(String secret, String issuer, String audience) {
    @Override public String toString() {
        return "JwtProperties[secret=<redacted>, issuer=" + issuer + ", audience=" + audience + "]";
    }
}
