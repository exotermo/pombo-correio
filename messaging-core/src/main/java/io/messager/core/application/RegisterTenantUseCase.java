package io.messager.core.application;

import io.messager.core.domain.Tenant;
import io.messager.core.domain.TenantId;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import org.springframework.security.crypto.password.PasswordEncoder;

// Registers a new tenant and generates its OAuth2 client_credentials pair. The plaintext
// clientSecret is returned only here, once — the store only ever keeps a hash of it.
public class RegisterTenantUseCase {
    private static final SecureRandom RANDOM = new SecureRandom();

    private final TenantRepository tenants;
    private final PasswordEncoder passwordEncoder;

    public RegisterTenantUseCase(TenantRepository tenants, PasswordEncoder passwordEncoder) {
        this.tenants = tenants;
        this.passwordEncoder = passwordEncoder;
    }

    public Result register(String name) {
        String clientId = "client_" + randomToken(16);
        String clientSecret = randomToken(32);
        Tenant tenant = new Tenant(TenantId.newId(), name, clientId, passwordEncoder.encode(clientSecret), Instant.now());
        Tenant saved = tenants.save(tenant);
        return new Result(saved, clientSecret);
    }

    private static String randomToken(int bytes) {
        byte[] buffer = new byte[bytes];
        RANDOM.nextBytes(buffer);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buffer);
    }

    public record Result(Tenant tenant, String clientSecret) { }
}
