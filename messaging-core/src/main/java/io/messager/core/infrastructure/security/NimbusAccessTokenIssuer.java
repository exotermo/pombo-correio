package io.messager.core.infrastructure.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.messager.core.application.AccessTokenIssuer;
import io.messager.core.domain.TenantId;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@EnableConfigurationProperties(JwtProperties.class)
public class NimbusAccessTokenIssuer implements AccessTokenIssuer {
    private static final long EXPIRES_IN_SECONDS = 900;

    private final JwtProperties properties;

    public NimbusAccessTokenIssuer(JwtProperties properties) {
        this.properties = properties;
    }

    @Override
    public IssuedToken issue(TenantId tenantId, String clientId, List<String> scopes) {
        return issue(tenantId, clientId, scopes, null);
    }

    @Override
    public IssuedToken issue(TenantId tenantId, String clientId, List<String> scopes, String integrationId) {
        Instant now = Instant.now();
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
            .subject(clientId)
            .issuer(properties.issuer())
            .audience(properties.audience())
            .claim("tenant_id", tenantId.value().toString())
            .claim("client_id", clientId)
            .claim("scope", scopes)
            .claim("token_use", integrationId == null ? "technical" : "integration")
            .claim("integration_id", integrationId)
            .issueTime(Date.from(now))
            .expirationTime(Date.from(now.plusSeconds(EXPIRES_IN_SECONDS)))
            .jwtID(UUID.randomUUID().toString())
            .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        try {
            jwt.sign(new MACSigner(new SecretKeySpec(properties.secret().getBytes(StandardCharsets.UTF_8), "HmacSHA256")));
        } catch (JOSEException exception) {
            throw new IllegalStateException("failed to sign access token", exception);
        }
        return new IssuedToken(jwt.serialize(), EXPIRES_IN_SECONDS);
    }
}
