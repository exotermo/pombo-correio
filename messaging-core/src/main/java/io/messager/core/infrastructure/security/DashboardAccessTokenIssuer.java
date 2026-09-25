package io.messager.core.infrastructure.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

@Component
public class DashboardAccessTokenIssuer {
    private final JwtProperties properties;
    public DashboardAccessTokenIssuer(JwtProperties properties) { this.properties = properties; }
    public String issue(UUID userId, UUID tenantId, String role) { return issue(userId, tenantId, role, null); }

    public String issue(UUID userId, UUID tenantId, String role, UUID sessionId) {
        Instant now = Instant.now();
        List<String> scopes = "ADMIN".equals(role) || "OWNER".equals(role)
            ? List.of("channels:manage", "messages:send", "callbacks:manage") : List.of();
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
            .subject(userId.toString()).issuer(properties.issuer()).audience(properties.audience())
            .claim("tenant_id", tenantId.toString()).claim("token_use", "dashboard")
            .claim("role", role).claim("scope", scopes).claim("sid", sessionId == null ? null : sessionId.toString())
            .issueTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(900)))
            .jwtID(UUID.randomUUID().toString()).build();
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        try {
            jwt.sign(new MACSigner(new SecretKeySpec(properties.secret().getBytes(StandardCharsets.UTF_8), "HmacSHA256")));
            return jwt.serialize();
        } catch (JOSEException exception) { throw new IllegalStateException("could not sign dashboard token"); }
    }
}
