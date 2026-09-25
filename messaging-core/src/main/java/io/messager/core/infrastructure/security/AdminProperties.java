package io.messager.core.infrastructure.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

// Bootstrap-only: whoever holds this shared secret can create tenants. Meant to be run by the
// operator standing up the stack, not exposed to end users — evolve to a proper admin identity
// once this moves past self-hosted/dev use, same "bootstrap now, real IdP later" spirit as the
// JWT secret (see JwtProperties / ADR-010 in the Hermes repo).
@ConfigurationProperties("messaging.admin")
public record AdminProperties(String token) {
    @Override public String toString() { return "AdminProperties[token=<redacted>]"; }
}
