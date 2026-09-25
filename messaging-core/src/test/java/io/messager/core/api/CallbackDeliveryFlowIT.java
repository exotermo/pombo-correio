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
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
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
 * Proves callback delivery end to end through the real (Postgres-polled) CallbackWorker: a
 * fresh inbound message enqueues a signed webhook, delivered to a real local HTTP server —
 * including the HMAC-SHA256 signature actually verifying against the registered secret.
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
class CallbackDeliveryFlowIT {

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
    @Autowired private ReceiveInboundMessageUseCase receiveInboundMessage;
    @Autowired private ContactRepository contacts;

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
        return tokenIssuer.issue(tenantId, "client_" + tenantId.value(), List.of("callbacks:manage")).value();
    }

    @Test
    void inboundMessageTriggersASignedCallbackDelivery() throws Exception {
        BlockingQueue<String> receivedBodies = new ArrayBlockingQueue<>(1);
        BlockingQueue<String> receivedSignatures = new ArrayBlockingQueue<>(1);

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/webhook", exchange -> {
            byte[] bodyBytes = exchange.getRequestBody().readAllBytes();
            receivedBodies.offer(new String(bodyBytes, StandardCharsets.UTF_8));
            receivedSignatures.offer(exchange.getRequestHeaders().getFirst("X-Signature"));
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        int port = server.getAddress().getPort();

        TenantId tenantId = newTenant();
        String token = tokenFor(tenantId);

        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        var registerResponse = restTemplate.exchange("/api/v1/callbacks", HttpMethod.POST,
            new HttpEntity<>("{\"url\":\"http://127.0.0.1:" + port + "/webhook\"}", headers),
            CallbackController.CallbackResponse.class);
        assertEquals(HttpStatus.CREATED, registerResponse.getStatusCode());
        String secret = registerResponse.getBody().secret();
        assertNotNull(secret);

        ChannelIdentity created = channels.save(ChannelIdentity.pendingPairing(tenantId, ChannelType.WHATSAPP));
        ChannelIdentity channel = channels.save(created.connected("+5511999999999"));

        // W8: a brand-new contact defaults to allowed=false (silent) — allow it up front so
        // this test can prove callback delivery, not the allowlist gate (covered elsewhere).
        Contact contact = contacts.findOrCreate(tenantId, ChannelType.WHATSAPP, "+5511888888888");
        contacts.updateAllowed(contact.id(), tenantId, true);

        receiveInboundMessage.receive(channel.id(), "wamid-callback-1", "+5511888888888", "oi mae");

        String body = receivedBodies.poll(10, TimeUnit.SECONDS);
        String signature = receivedSignatures.poll(1, TimeUnit.SECONDS);
        assertNotNull(body, "expected the callback worker to deliver within the poll window");
        assertTrue(body.contains("\"externalMessageId\":\"wamid-callback-1\""));
        assertTrue(body.contains("\"text\":\"oi mae\""));

        String expectedSignature = "sha256=" + hmacSha256Hex(secret, body);
        assertEquals(expectedSignature, signature, "signature must verify against the secret returned at registration");
    }

    private static String hmacSha256Hex(String secret, String payload) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] hash = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
        return java.util.HexFormat.of().formatHex(hash);
    }
}
