package io.messager.core.api;

import static org.junit.jupiter.api.Assertions.*;

import io.messager.core.application.ChannelIdentityRepository;
import io.messager.core.application.TenantRepository;
import io.messager.core.domain.ChannelIdentity;
import io.messager.core.domain.ChannelType;
import io.messager.core.domain.Tenant;
import io.messager.core.domain.TenantId;
import java.util.UUID;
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
 * Proves POST /internal/whatsapp/inbound-messages' HTTP contract: auth, validation, and status
 * codes for each rejection case (see ReceiveInboundMessageUseCaseIT for the persistence/
 * idempotency contract this endpoint delegates to).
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
    "messaging.whatsapp.internal-token=test-internal-token",
    "spring.jpa.properties.hibernate.default_schema=messaging_core"
})
class InboundMessageWebhookIT {

    @TestConfiguration
    static class TestBeans {
        @Bean
        @ServiceConnection
        PostgreSQLContainer<?> postgresContainer() {
            return new PostgreSQLContainer<>("postgres:17-alpine");
        }
    }

    @Autowired private TestRestTemplate restTemplate;
    @Autowired private ChannelIdentityRepository channels;
    @Autowired private TenantRepository tenants;

    private TenantId newTenant() {
        var tenant = new Tenant(TenantId.newId(), "Test Tenant", "client_" + UUID.randomUUID(), "hash", java.time.Instant.now());
        return tenants.save(tenant).id();
    }

    private ChannelIdentity connectedChannel() {
        ChannelIdentity identity = channels.save(ChannelIdentity.pendingPairing(newTenant(), ChannelType.WHATSAPP));
        return channels.save(identity.connected("+5511999999999"));
    }

    private HttpHeaders headersWithToken(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) headers.set("X-Internal-Token", token);
        return headers;
    }

    // A well-formed (but otherwise arbitrary) body — these two tests exercise the token check
    // in isolation, so the payload itself must not fail validation first.
    private static String validBody() {
        return """
            {"channelIdentityId":"%s","externalMessageId":"m1","from":"+5511888888888","text":"oi"}"""
            .formatted(java.util.UUID.randomUUID());
    }

    @Test
    void missingTokenIsRejected() {
        var response = restTemplate.exchange("/internal/whatsapp/inbound-messages", HttpMethod.POST,
            new HttpEntity<>(validBody(), headersWithToken(null)), String.class);
        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
    }

    @Test
    void wrongTokenIsRejected() {
        var response = restTemplate.exchange("/internal/whatsapp/inbound-messages", HttpMethod.POST,
            new HttpEntity<>(validBody(), headersWithToken("wrong-token")), String.class);
        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
    }

    @Test
    void malformedJsonIsRejected() {
        var response = restTemplate.exchange("/internal/whatsapp/inbound-messages", HttpMethod.POST,
            new HttpEntity<>("not json", headersWithToken("test-internal-token")), String.class);
        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
    }

    @Test
    void invalidUuidIsRejected() {
        String body = """
            {"channelIdentityId":"not-a-uuid","externalMessageId":"m1","from":"+5511888888888","text":"oi"}""";
        var response = restTemplate.exchange("/internal/whatsapp/inbound-messages", HttpMethod.POST,
            new HttpEntity<>(body, headersWithToken("test-internal-token")), String.class);
        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
    }

    @Test
    void unknownChannelReturnsNotFound() {
        String body = """
            {"channelIdentityId":"%s","externalMessageId":"m1","from":"+5511888888888","text":"oi"}"""
            .formatted(java.util.UUID.randomUUID());
        var response = restTemplate.exchange("/internal/whatsapp/inbound-messages", HttpMethod.POST,
            new HttpEntity<>(body, headersWithToken("test-internal-token")), String.class);
        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
    }

    @Test
    void pendingPairingChannelReturnsConflict() {
        ChannelIdentity identity = channels.save(ChannelIdentity.pendingPairing(newTenant(), ChannelType.WHATSAPP));
        String body = """
            {"channelIdentityId":"%s","externalMessageId":"m1","from":"+5511888888888","text":"oi"}"""
            .formatted(identity.id().value());
        var response = restTemplate.exchange("/internal/whatsapp/inbound-messages", HttpMethod.POST,
            new HttpEntity<>(body, headersWithToken("test-internal-token")), String.class);
        assertEquals(HttpStatus.CONFLICT, response.getStatusCode());
    }

    @Test
    void oversizedTextIsRejected() {
        ChannelIdentity channel = connectedChannel();
        String hugeText = "a".repeat(16_001);
        String body = """
            {"channelIdentityId":"%s","externalMessageId":"m1","from":"+5511888888888","text":"%s"}"""
            .formatted(channel.id().value(), hugeText);
        var response = restTemplate.exchange("/internal/whatsapp/inbound-messages", HttpMethod.POST,
            new HttpEntity<>(body, headersWithToken("test-internal-token")), String.class);
        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
    }

    @Test
    void blankFromIsRejected() {
        ChannelIdentity channel = connectedChannel();
        String body = """
            {"channelIdentityId":"%s","externalMessageId":"m1","from":"","text":"oi"}"""
            .formatted(channel.id().value());
        var response = restTemplate.exchange("/internal/whatsapp/inbound-messages", HttpMethod.POST,
            new HttpEntity<>(body, headersWithToken("test-internal-token")), String.class);
        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
    }

    @Test
    void validMessageIsAcceptedAndRedeliveryIsFlaggedDuplicate() {
        ChannelIdentity channel = connectedChannel();
        String body = """
            {"channelIdentityId":"%s","externalMessageId":"m1","from":"+5511888888888","text":"oi"}"""
            .formatted(channel.id().value());
        HttpEntity<String> request = new HttpEntity<>(body, headersWithToken("test-internal-token"));

        var first = restTemplate.exchange("/internal/whatsapp/inbound-messages", HttpMethod.POST, request, InternalWhatsAppController.InboundMessageResponse.class);
        assertEquals(HttpStatus.ACCEPTED, first.getStatusCode());
        assertFalse(first.getBody().duplicate());

        var second = restTemplate.exchange("/internal/whatsapp/inbound-messages", HttpMethod.POST, request, InternalWhatsAppController.InboundMessageResponse.class);
        assertEquals(HttpStatus.ACCEPTED, second.getStatusCode());
        assertTrue(second.getBody().duplicate());
    }
}
