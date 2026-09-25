package io.messager.core.api;

import static org.junit.jupiter.api.Assertions.*;

import io.messager.core.support.ApiIT;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/** Credential-guessing surfaces (oauth/login/reset) are throttled per IP; kept apart because these limits are per-IP for the whole context. */
@TestPropertySource(properties = {
    "messaging.rate-limit.oauth-token-per-minute=3",
    "messaging.rate-limit.login-per-minute=2",
    "messaging.rate-limit.password-reset-per-minute=2"
})
class CredentialRateLimitIT extends ApiIT {
    private static void assertRateLimited(Resp response) {
        assertEquals(429, response.status());
        assertEquals("rate_limited", response.json().path("code").asText());
        assertEquals("too many requests", response.json().path("message").asText());
        long retryAfter = Long.parseLong(response.header("Retry-After"));
        assertTrue(retryAfter >= 1 && retryAfter <= 30, "Retry-After=" + retryAfter);
        assertNotNull(response.header("X-Request-Id"));
    }

    @Test
    void oauthTokenEndpointIsThrottledByIpAndClient() {
        String clientId = "client-" + UUID.randomUUID();
        for (int i = 0; i < 3; i++) assertEquals(401, oauth(clientId, "wrong-" + i).status());
        assertRateLimited(oauth(clientId, "wrong-again"));
        assertRateLimited(oauth("another-" + UUID.randomUUID(), "x"));
    }

    @Test
    void humanLoginAndPasswordResetAreThrottled() {
        String body = "{\"email\":\"nobody-" + UUID.randomUUID() + "@example.com\",\"password\":\"whatever-password\"}";
        // 2 allowed (rejected as invalid credentials), the 3rd is throttled before reaching the login logic
        assertEquals(401, post("/api/v1/dashboard-auth/login", null, body).status());
        assertEquals(401, post("/api/v1/dashboard-auth/login", null, body).status());
        assertRateLimited(post("/api/v1/dashboard-auth/login", null, body));
        assertNotEquals(429, post("/api/v1/dashboard-auth/password-reset/request", null, "{\"email\":\"a@example.com\"}").status());
        assertNotEquals(429, post("/api/v1/dashboard-auth/password-reset/request", null, "{\"email\":\"b@example.com\"}").status());
        assertRateLimited(post("/api/v1/dashboard-auth/password-reset/request", null, "{\"email\":\"c@example.com\"}"));
    }

}
