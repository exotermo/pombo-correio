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
import org.springframework.http.*;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Proves the generic channel-registration flow end to end against the mock WhatsApp adapter
 * (etapa W3) — the real Baileys-backed adapter (etapa W5) swaps in behind the same
 * ChannelAdapter port without this flow changing shape.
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
class ChannelRegistrationIT {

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
    void registerAndFetchChannel() {
        String accessToken = bootstrapTenantAndGetToken("Acme");

        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(accessToken);
        headers.setContentType(MediaType.APPLICATION_JSON);
        var registerResponse = restTemplate.exchange("/api/v1/channels", HttpMethod.POST,
            new HttpEntity<>("{\"channelType\":\"WHATSAPP\"}", headers), ChannelController.ChannelResponse.class);

        assertEquals(HttpStatus.OK, registerResponse.getStatusCode());
        var created = registerResponse.getBody();
        assertNotNull(created);
        assertEquals("PENDING_PAIRING", created.status());
        assertEquals("WHATSAPP", created.channelType());
        assertNotNull(created.qrCode());

        HttpHeaders bearerOnly = new HttpHeaders();
        bearerOnly.setBearerAuth(accessToken);
        var getResponse = restTemplate.exchange("/api/v1/channels/" + created.id(), HttpMethod.GET,
            new HttpEntity<>(bearerOnly), ChannelController.ChannelResponse.class);
        assertEquals(HttpStatus.OK, getResponse.getStatusCode());
        assertEquals(created.id(), getResponse.getBody().id());
    }

    @Test
    void channelFromOtherTenantIsNotVisible() {
        String tokenA = bootstrapTenantAndGetToken("TenantA");
        String tokenB = bootstrapTenantAndGetToken("TenantB");

        HttpHeaders headersA = new HttpHeaders();
        headersA.setBearerAuth(tokenA);
        headersA.setContentType(MediaType.APPLICATION_JSON);
        var created = restTemplate.exchange("/api/v1/channels", HttpMethod.POST,
            new HttpEntity<>("{\"channelType\":\"WHATSAPP\"}", headersA), ChannelController.ChannelResponse.class).getBody();
        assertNotNull(created);

        HttpHeaders headersB = new HttpHeaders();
        headersB.setBearerAuth(tokenB);
        var response = restTemplate.exchange("/api/v1/channels/" + created.id(), HttpMethod.GET,
            new HttpEntity<>(headersB), String.class);
        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
    }

    @Test
    void repairKeepsTheSameChannelAndIsTenantScoped() {
        String tokenA = bootstrapTenantAndGetToken("RepairA");
        String tokenB = bootstrapTenantAndGetToken("RepairB");
        HttpHeaders headersA = new HttpHeaders();
        headersA.setBearerAuth(tokenA);
        headersA.setContentType(MediaType.APPLICATION_JSON);
        var created = restTemplate.exchange("/api/v1/channels", HttpMethod.POST,
            new HttpEntity<>("{\"channelType\":\"WHATSAPP\"}", headersA), ChannelController.ChannelResponse.class).getBody();
        assertNotNull(created);

        var repaired = restTemplate.exchange("/api/v1/channels/" + created.id() + "/repair", HttpMethod.POST,
            new HttpEntity<>(headersA), ChannelController.ChannelResponse.class);
        assertEquals(HttpStatus.OK, repaired.getStatusCode());
        assertEquals(created.id(), repaired.getBody().id());
        assertEquals("PENDING_PAIRING", repaired.getBody().status());
        assertTrue(repaired.getBody().qrCode().startsWith("mock-qr-repair-"));

        HttpHeaders headersB = new HttpHeaders();
        headersB.setBearerAuth(tokenB);
        assertEquals(HttpStatus.NOT_FOUND, restTemplate.exchange("/api/v1/channels/" + created.id() + "/repair", HttpMethod.POST,
            new HttpEntity<>(headersB), String.class).getStatusCode());

        restTemplate.exchange("/api/v1/channels/" + created.id() + "/cancel", HttpMethod.POST, new HttpEntity<>(headersA), String.class);
        var afterCancel = restTemplate.exchange("/api/v1/channels/" + created.id() + "/repair", HttpMethod.POST,
            new HttpEntity<>(headersA), String.class);
        assertEquals(HttpStatus.CONFLICT, afterCancel.getStatusCode());
        assertTrue(afterCancel.getBody().contains("channel_canceled"));
    }

    private String bootstrapTenantAndGetToken(String tenantName) {
        HttpHeaders adminHeaders = new HttpHeaders();
        adminHeaders.setContentType(MediaType.APPLICATION_JSON);
        adminHeaders.set("X-Admin-Token", "test-admin-token");
        var created = restTemplate.exchange("/api/v1/admin/tenants", HttpMethod.POST,
            new HttpEntity<>("{\"name\":\"" + tenantName + "\"}", adminHeaders), AdminController.TenantCreatedResponse.class).getBody();
        assertNotNull(created);

        HttpHeaders tokenHeaders = new HttpHeaders();
        tokenHeaders.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        String credentials = Base64.getEncoder().encodeToString((created.clientId() + ":" + created.clientSecret()).getBytes(StandardCharsets.UTF_8));
        tokenHeaders.set("Authorization", "Basic " + credentials);
        var token = restTemplate.exchange("/oauth/token", HttpMethod.POST,
            new HttpEntity<>("grant_type=client_credentials", tokenHeaders), AuthController.TokenResponse.class).getBody();
        assertNotNull(token);
        return token.access_token();
    }
}
