package io.messager.core.api;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Proves the whole client_credentials round trip end to end: bootstrap a tenant with the admin
 * token, exchange its client_id/client_secret for an access token, and confirm the token is
 * required (and sufficient) to reach an authenticated route. See AuthController/
 * SecurityConfiguration/AdminController for the pieces this exercises together.
 *
 * mock-whatsapp: this test never touches channels, but the full app context still wires
 * SidecarWhatsAppAdapter outside that profile, which requires sidecar config this test doesn't
 * set — same reason ChannelRegistrationIT uses it.
 *
 * How to run: `mvn -pl messaging-core verify` (needs a reachable Docker daemon).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("mock-whatsapp")
@Testcontainers
@TestPropertySource(properties = {
    "messaging.jwt.secret=test-secret-at-least-32-bytes-long-000000",
    "messaging.jwt.issuer=test-issuer",
    "messaging.jwt.audience=test-audience",
    "messaging.admin.token=test-admin-token",
    "spring.jpa.properties.hibernate.default_schema=messaging_core"
})
class AuthFlowIT {

    @TestConfiguration
    static class TestBeans {
        @Bean
        @ServiceConnection
        PostgreSQLContainer<?> postgresContainer() {
            return new PostgreSQLContainer<>("postgres:17-alpine");
        }
    }

    @Autowired private TestRestTemplate restTemplate;

    @Test
    void fullClientCredentialsRoundTrip() {
        var createResponse = restTemplate.exchange("/api/v1/admin/tenants", org.springframework.http.HttpMethod.POST,
            new HttpEntity<>("{\"name\":\"Acme\"}", jsonHeadersWithAdminToken("test-admin-token")),
            AdminController.TenantCreatedResponse.class);
        assertEquals(HttpStatus.OK, createResponse.getStatusCode());
        var created = createResponse.getBody();
        assertNotNull(created);
        assertNotNull(created.clientSecret());

        var tokenResponse = restTemplate.exchange("/oauth/token", org.springframework.http.HttpMethod.POST,
            new HttpEntity<>("grant_type=client_credentials", formHeadersWithBasicAuth(created.clientId(), created.clientSecret())),
            AuthController.TokenResponse.class);
        assertEquals(HttpStatus.OK, tokenResponse.getStatusCode());
        var token = tokenResponse.getBody();
        assertNotNull(token);
        assertNotNull(token.access_token());
        assertEquals("Bearer", token.token_type());

        var withoutToken = restTemplate.getForEntity("/api/v1/channels", String.class);
        assertEquals(HttpStatus.UNAUTHORIZED, withoutToken.getStatusCode());

        HttpHeaders bearerHeaders = new HttpHeaders();
        bearerHeaders.setBearerAuth(token.access_token());
        var withToken = restTemplate.exchange("/api/v1/channels", org.springframework.http.HttpMethod.GET,
            new HttpEntity<>(bearerHeaders), String.class);
        assertNotEquals(HttpStatus.UNAUTHORIZED, withToken.getStatusCode(), "a valid token must not be rejected as unauthorized");
    }

    @Test
    void wrongAdminTokenIsRejected() {
        var response = restTemplate.exchange("/api/v1/admin/tenants", org.springframework.http.HttpMethod.POST,
            new HttpEntity<>("{\"name\":\"Acme\"}", jsonHeadersWithAdminToken("wrong-token")),
            String.class);
        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
    }

    @Test
    void wrongClientSecretIsRejected() {
        var createResponse = restTemplate.exchange("/api/v1/admin/tenants", org.springframework.http.HttpMethod.POST,
            new HttpEntity<>("{\"name\":\"Acme2\"}", jsonHeadersWithAdminToken("test-admin-token")),
            AdminController.TenantCreatedResponse.class);
        var created = createResponse.getBody();
        assertNotNull(created);

        var tokenResponse = restTemplate.exchange("/oauth/token", org.springframework.http.HttpMethod.POST,
            new HttpEntity<>("grant_type=client_credentials", formHeadersWithBasicAuth(created.clientId(), "wrong-secret")),
            String.class);
        assertEquals(HttpStatus.UNAUTHORIZED, tokenResponse.getStatusCode());
    }

    private static HttpHeaders jsonHeadersWithAdminToken(String adminToken) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-Admin-Token", adminToken);
        return headers;
    }

    private static HttpHeaders formHeadersWithBasicAuth(String clientId, String clientSecret) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        String credentials = Base64.getEncoder().encodeToString((clientId + ":" + clientSecret).getBytes(StandardCharsets.UTF_8));
        headers.set("Authorization", "Basic " + credentials);
        return headers;
    }
}
