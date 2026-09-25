package io.messager.core.infrastructure.security;

import java.util.UUID;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * Rejects dashboard access tokens whose session was revoked/expired, whose user was disabled or removed, or whose
 * role changed since issue (the SPA then transparently refreshes and gets the new role). Tokens without a session id
 * (issued before sessions existed) fall back to plain expiry.
 */
final class DashboardSessionValidator implements OAuth2TokenValidator<Jwt> {
    private final DashboardSessions sessions;

    DashboardSessionValidator(DashboardSessions sessions) { this.sessions = sessions; }

    @Override
    public OAuth2TokenValidatorResult validate(Jwt jwt) {
        if (!"dashboard".equals(jwt.getClaimAsString("token_use"))) return OAuth2TokenValidatorResult.success();
        String sid = jwt.getClaimAsString("sid");
        if (sid == null) return OAuth2TokenValidatorResult.success();
        try {
            var snapshot = sessions.snapshot(UUID.fromString(sid));
            if (snapshot.valid() && snapshot.role() != null && snapshot.role().equals(jwt.getClaimAsString("role"))) return OAuth2TokenValidatorResult.success();
        } catch (IllegalArgumentException ignored) {
            // malformed sid falls through to failure
        }
        return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "session is no longer valid", null));
    }
}
