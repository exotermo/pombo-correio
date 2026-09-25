package io.messager.core.api;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import io.messager.core.application.AccessTokenIssuer;
import io.messager.core.application.ChannelIdentityRepository;
import io.messager.core.application.ContactRepository;
import io.messager.core.application.ReceiveInboundMessageUseCase;
import io.messager.core.application.TenantRepository;
import io.messager.core.domain.ChannelIdentity;
import io.messager.core.domain.ChannelType;
import io.messager.core.domain.Contact;
import io.messager.core.domain.Tenant;
import io.messager.core.domain.TenantId;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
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
 * Proves W8 (anti-spam/allowlist): a fresh contact starts silent (no callback until allowed),
 * GET /api/v1/contacts + allow/block are tenant-scoped, GET /api/v1/channels lists only the
 * caller's own channels, and outbound send is rate-limited per conversation.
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
    "messaging.rate-limit.outbound-per-minute=3",
    "spring.jpa.properties.hibernate.default_schema=messaging_core"
})
class W8AllowlistAndRateLimitIT {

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
    @Autowired private ContactRepository contacts;
    @Autowired private TenantRepository tenants;
    @Autowired private AccessTokenIssuer tokenIssuer;
    @Autowired private ReceiveInboundMessageUseCase receiveInboundMessage;

    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) server.stop(0);
    }

    private TenantId newTenant() {
        var tenant = new Tenant(TenantId.newId(), "Test Tenant", "client_" + UUID.randomUUID(), "hash", Instant.now());
        return tenants.save(tenant).id();
    }

    private String tokenFor(TenantId tenantId) {
        return tokenIssuer.issue(tenantId, "client_" + tenantId.value(), List.of("messages:send", "callbacks:manage", "channels:manage")).value();
    }

    private ChannelIdentity connectedChannel(TenantId tenantId) {
        ChannelIdentity identity = channels.save(ChannelIdentity.pendingPairing(tenantId, ChannelType.WHATSAPP));
        return channels.save(identity.connected("+5511999999999"));
    }

    @Test
    void inboundFromNewContactPersistsButDoesNotCallbackUntilAllowed() throws Exception {
        BlockingQueue<String> receivedBodies = new ArrayBlockingQueue<>(2);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/webhook", exchange -> {
            receivedBodies.offer(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        int port = server.getAddress().getPort();

        TenantId tenantId = newTenant();
        String token = tokenFor(tenantId);
        ChannelIdentity channel = connectedChannel(tenantId);

        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        restTemplate.exchange("/api/v1/callbacks", HttpMethod.POST,
            new HttpEntity<>("{\"url\":\"http://127.0.0.1:" + port + "/webhook\"}", headers), CallbackController.CallbackResponse.class);

        var first = receiveInboundMessage.receive(channel.id(), "wamid-allowlist-1", "+5511888888888", "oi mae");
        assertTrue(first.accepted());
        assertNull(receivedBodies.poll(3, TimeUnit.SECONDS), "callback must not fire for a not-yet-allowed contact");

        List<Contact> found = contacts.findByTenantId(tenantId);
        assertEquals(1, found.size());
        assertFalse(found.get(0).allowed(), "a brand-new contact must default to not allowed");

        HttpHeaders allowHeaders = new HttpHeaders();
        allowHeaders.setBearerAuth(token);
        var allowResponse = restTemplate.exchange("/api/v1/contacts/" + found.get(0).id().value() + "/allow", HttpMethod.POST,
            new HttpEntity<>(allowHeaders), ContactController.ContactResponse.class);
        assertEquals(HttpStatus.OK, allowResponse.getStatusCode());
        assertTrue(allowResponse.getBody().allowed());

        receiveInboundMessage.receive(channel.id(), "wamid-allowlist-2", "+5511888888888", "de novo");
        String body = receivedBodies.poll(10, TimeUnit.SECONDS);
        assertNotNull(body, "once allowed, the next fresh inbound message must fire a callback");
        assertTrue(body.contains("wamid-allowlist-2"));
    }

    @Test
    void contactsAndChannelsAreScopedPerTenant() {
        TenantId tenantA = newTenant();
        TenantId tenantB = newTenant();
        String tokenA = tokenFor(tenantA);
        String tokenB = tokenFor(tenantB);
        ChannelIdentity channelA = connectedChannel(tenantA);
        connectedChannel(tenantB);
        receiveInboundMessage.receive(channelA.id(), "wamid-scope-1", "+5511777777777", "oi");

        HttpHeaders headersA = new HttpHeaders();
        headersA.setBearerAuth(tokenA);
        var contactsA = restTemplate.exchange("/api/v1/contacts", HttpMethod.GET,
            new HttpEntity<>(headersA), ContactController.ContactResponse[].class).getBody();
        assertEquals(1, contactsA.length);

        HttpHeaders headersB = new HttpHeaders();
        headersB.setBearerAuth(tokenB);
        var contactsB = restTemplate.exchange("/api/v1/contacts", HttpMethod.GET,
            new HttpEntity<>(headersB), ContactController.ContactResponse[].class).getBody();
        assertEquals(0, contactsB.length, "tenant B must not see tenant A's contacts");

        var channelsA = restTemplate.exchange("/api/v1/channels", HttpMethod.GET,
            new HttpEntity<>(headersA), ChannelController.ChannelSummary[].class).getBody();
        assertEquals(1, channelsA.length);
        assertEquals(channelA.id().value().toString(), channelsA[0].id());

        var allowOtherTenantsContact = restTemplate.exchange(
            "/api/v1/contacts/" + contactsA[0].id() + "/allow", HttpMethod.POST,
            new HttpEntity<>(headersB), String.class);
        assertEquals(HttpStatus.NOT_FOUND, allowOtherTenantsContact.getStatusCode(),
            "tenant B must not be able to allow a contact that belongs to tenant A");
    }

    @Test
    void outboundSendIsRateLimitedPerConversation() {
        TenantId tenantId = newTenant();
        String token = tokenFor(tenantId);
        ChannelIdentity channel = connectedChannel(tenantId);

        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        String body = "{\"channelIdentityId\":\"" + channel.id().value() + "\",\"to\":\"+5511666666666\",\"text\":\"oi\"}";

        for (int i = 0; i < 3; i++) {
            var response = restTemplate.exchange("/api/v1/messages", HttpMethod.POST, new HttpEntity<>(body, headers), String.class);
            assertEquals(HttpStatus.ACCEPTED, response.getStatusCode(), "message " + i + " should be within the limit");
        }

        var overLimit = restTemplate.exchange("/api/v1/messages", HttpMethod.POST, new HttpEntity<>(body, headers), ApiExceptionHandler.ErrorResponse.class);
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, overLimit.getStatusCode());
        assertEquals("rate_limit_exceeded", overLimit.getBody().code());
    }
}
