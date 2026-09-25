package io.messager.core.api;

import io.messager.core.domain.TenantId;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.server.ResponseStatusException;

/**
 * The only way controllers learn the tenant/integration: from the verified JWT, never from a
 * body, query string or path. A missing or malformed claim is a 403, never a 500.
 */
public final class TokenClaims {
    private TokenClaims() { }

    public static TenantId tenant(Jwt jwt) { return new TenantId(tenantUuid(jwt)); }

    public static UUID tenantUuid(Jwt jwt) {
        String value = jwt == null ? null : jwt.getClaimAsString("tenant_id");
        if (value == null) throw forbidden();
        try { return UUID.fromString(value); } catch (IllegalArgumentException e) { throw forbidden(); }
    }

    public static Optional<UUID> integrationId(Jwt jwt) {
        String value = jwt.getClaimAsString("integration_id");
        if (value == null) return Optional.empty();
        try { return Optional.of(UUID.fromString(value)); } catch (IllegalArgumentException e) { throw forbidden(); }
    }

    public static String actor(Jwt jwt) {
        String sub = jwt.getSubject();
        return sub == null ? "system" : sub;
    }

    private static ResponseStatusException forbidden() { return new ResponseStatusException(HttpStatus.FORBIDDEN); }
}
