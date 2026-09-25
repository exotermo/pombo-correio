package io.messager.core.api;

import static org.junit.jupiter.api.Assertions.*;

import io.messager.core.application.AccessTokenIssuer;
import io.messager.core.application.ChannelIdentityRepository;
import io.messager.core.application.TenantRepository;
import io.messager.core.domain.ChannelIdentity;
import io.messager.core.domain.ChannelType;
import io.messager.core.domain.Tenant;
import io.messager.core.domain.TenantId;
import java.time.Instant;
import java.util.List;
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
 * Proves the outbound send flow end to end through the real (Postgres-polled) OutboundWorker
 * — not just the use case in isolation: POST /api/v1/messages returns 202 immediately, and
 * within a couple of worker ticks the message reaches SENT with an externalMessageId, via
 * MockWhatsAppAdapter (etapa W3) standing in for the WhatsApp sidecar.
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
class OutboundMessageFlowIT {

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
    @Autowired private AccessTokenIssuer tokenIssuer;

    private TenantId newTenant() {
        var tenant = new Tenant(TenantId.newId(), "Test Tenant", "client_" + UUID.randomUUID(), "hash", Instant.now());
        return tenants.save(tenant).id();
    }

    private String tokenFor(TenantId tenantId) {
        return tokenIssuer.issue(tenantId, "client_" + tenantId.value(), List.of("messages:send")).value();
    }

    @Test
    void sendMessageReachesSentViaTheRealWorker() throws InterruptedException {
        TenantId tenantId = newTenant();
        ChannelIdentity created = channels.save(ChannelIdentity.pendingPairing(tenantId, ChannelType.WHATSAPP));
        ChannelIdentity channel = channels.save(created.connected("+5511999999999"));

        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(tokenFor(tenantId));
        headers.setContentType(MediaType.APPLICATION_JSON);
        String body = "{\"channelIdentityId\":\"" + channel.id().value() + "\",\"to\":\"+5511888888888\",\"text\":\"oi\"}";

        var sendResponse = restTemplate.exchange("/api/v1/messages", HttpMethod.POST,
            new HttpEntity<>(body, headers), MessageController.MessageResponse.class);
        assertEquals(HttpStatus.ACCEPTED, sendResponse.getStatusCode());
        var sent = sendResponse.getBody();
        assertNotNull(sent);
        assertEquals("QUEUED", sent.status());

        HttpHeaders getHeaders = new HttpHeaders();
        getHeaders.setBearerAuth(tokenFor(tenantId));

        MessageController.MessageResponse latest = null;
        for (int i = 0; i < 30; i++) {
            var pollResponse = restTemplate.exchange("/api/v1/messages/" + sent.id(), HttpMethod.GET,
                new HttpEntity<>(getHeaders), MessageController.MessageResponse.class);
            assertEquals(HttpStatus.OK, pollResponse.getStatusCode());
            latest = pollResponse.getBody();
            if (latest != null && "SENT".equals(latest.status())) break;
            Thread.sleep(300);
        }

        assertNotNull(latest);
        assertEquals("SENT", latest.status(), "worker should have delivered the message within the poll window");
        assertNotNull(latest.externalMessageId());
    }
}
