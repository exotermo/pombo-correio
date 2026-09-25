package io.messager.core.application;

import static org.junit.jupiter.api.Assertions.*;

import io.messager.core.domain.*;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Proves ReceiveInboundMessageUseCase's persistence/idempotency contract directly, without
 * going through HTTP (see InboundMessageWebhookIT for the controller-level contract:
 * status codes, auth, validation). Both are needed — this one is the only place that can prove
 * true concurrent delivery of the same event never produces two rows.
 *
 * How to run: `mvn -pl messaging-core verify` (needs a reachable Docker daemon).
 */
@SpringBootTest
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
class ReceiveInboundMessageUseCaseIT {

    @TestConfiguration
    static class TestBeans {
        @Bean
        @ServiceConnection
        PostgreSQLContainer<?> postgresContainer() {
            return new PostgreSQLContainer<>("postgres:17-alpine");
        }
    }

    @Autowired private ReceiveInboundMessageUseCase useCase;
    @Autowired private ChannelIdentityRepository channels;
    @Autowired private ContactRepository contacts;
    @Autowired private ConversationRepository conversations;
    @Autowired private TenantRepository tenants;
    @Autowired private JdbcTemplate jdbc;

    private TenantId newTenant() {
        var tenant = new Tenant(TenantId.newId(), "Test Tenant", "client_" + UUID.randomUUID(), "hash", java.time.Instant.now());
        return tenants.save(tenant).id();
    }

    private ChannelIdentity connectedChannel() {
        ChannelIdentity identity = channels.save(ChannelIdentity.pendingPairing(newTenant(), ChannelType.WHATSAPP));
        return channels.save(identity.connected("+5511999999999"));
    }

    @Test
    void newMessageCreatesContactConversationAndInboundMessage() {
        ChannelIdentity channel = connectedChannel();

        var result = useCase.receive(channel.id(), "wamid-1", "+5511888888888", "oi");

        assertTrue(result.accepted());
        assertFalse(result.duplicate());
        assertEquals("oi", result.message().content());

        Integer contactCount = jdbc.queryForObject("SELECT count(*) FROM messaging_core.contacts WHERE tenant_id = ?", Integer.class, channel.tenantId().value());
        Integer conversationCount = jdbc.queryForObject("SELECT count(*) FROM messaging_core.conversations WHERE channel_identity_id = ?", Integer.class, channel.id().value());
        // Scoped by conversation_id, not a bare table-wide count: every test in this class
        // shares the same Postgres container/schema (no per-test transaction rollback), so an
        // unscoped count would pick up rows other tests wrote too.
        Integer messageCount = jdbc.queryForObject("SELECT count(*) FROM messaging_core.inbound_messages WHERE conversation_id = ?",
            Integer.class, result.message().conversationId().value());
        assertEquals(1, contactCount);
        assertEquals(1, conversationCount);
        assertEquals(1, messageCount);
    }

    @Test
    void secondMessageFromSameContactReusesContactAndConversation() {
        ChannelIdentity channel = connectedChannel();

        var first = useCase.receive(channel.id(), "wamid-1", "+5511888888888", "oi");
        var second = useCase.receive(channel.id(), "wamid-2", "+5511888888888", "tudo bem?");

        assertFalse(second.duplicate());
        Integer contactCount = jdbc.queryForObject("SELECT count(*) FROM messaging_core.contacts WHERE tenant_id = ?", Integer.class, channel.tenantId().value());
        Integer conversationCount = jdbc.queryForObject("SELECT count(*) FROM messaging_core.conversations WHERE channel_identity_id = ?", Integer.class, channel.id().value());
        Integer messageCount = jdbc.queryForObject("SELECT count(*) FROM messaging_core.inbound_messages WHERE conversation_id = ?",
            Integer.class, second.message().conversationId().value());
        assertEquals(1, contactCount, "same contact should be reused, not duplicated");
        assertEquals(1, conversationCount, "same conversation should be reused, not duplicated");
        assertEquals(2, messageCount);
    }

    @Test
    void sameMessageDeliveredTwiceIsNotDuplicated() {
        ChannelIdentity channel = connectedChannel();

        var first = useCase.receive(channel.id(), "wamid-1", "+5511888888888", "oi");
        var redelivery = useCase.receive(channel.id(), "wamid-1", "+5511888888888", "oi");

        assertFalse(first.duplicate());
        assertTrue(redelivery.duplicate());
        assertEquals(first.message().id(), redelivery.message().id());

        Integer messageCount = jdbc.queryForObject("SELECT count(*) FROM messaging_core.inbound_messages WHERE conversation_id = ?",
            Integer.class, first.message().conversationId().value());
        assertEquals(1, messageCount);
    }

    @Test
    void concurrentDeliveriesOfSameEventProduceExactlyOneMessage() throws Exception {
        ChannelIdentity channel = connectedChannel();
        CyclicBarrier startTogether = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<ReceiveInboundMessageUseCase.Result>> attempts = List.of(
                pool.submit(() -> { startTogether.await(); return useCase.receive(channel.id(), "wamid-race", "+5511888888888", "race"); }),
                pool.submit(() -> { startTogether.await(); return useCase.receive(channel.id(), "wamid-race", "+5511888888888", "race"); })
            );

            int fresh = 0;
            int duplicate = 0;
            for (var attempt : attempts) {
                var result = attempt.get(10, TimeUnit.SECONDS);
                if (result.duplicate()) duplicate++; else fresh++;
            }

            assertEquals(1, fresh, "exactly one concurrent delivery should be the fresh insert");
            assertEquals(1, duplicate, "the other should observe it as a duplicate");
            Integer messageCount = jdbc.queryForObject(
                "SELECT count(*) FROM messaging_core.inbound_messages im JOIN messaging_core.conversations c ON c.id = im.conversation_id WHERE c.channel_identity_id = ? AND im.external_message_id = ?",
                Integer.class, channel.id().value(), "wamid-race");
            assertEquals(1, messageCount, "no duplicate row should ever be created under concurrency");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void unknownChannelIsRejected() {
        assertThrows(ReceiveInboundMessageUseCase.ChannelNotFoundException.class,
            () -> useCase.receive(ChannelIdentityId.newId(), "wamid-1", "+5511888888888", "oi"));
    }

    @Test
    void pendingPairingChannelIsRejected() {
        ChannelIdentity identity = channels.save(ChannelIdentity.pendingPairing(newTenant(), ChannelType.WHATSAPP));
        assertThrows(ReceiveInboundMessageUseCase.ChannelNotConnectedException.class,
            () -> useCase.receive(identity.id(), "wamid-1", "+5511888888888", "oi"));
    }

    @Test
    void disconnectedChannelIsRejected() {
        ChannelIdentity identity = connectedChannel();
        ChannelIdentity disconnected = channels.save(identity.disconnected());
        assertThrows(ReceiveInboundMessageUseCase.ChannelNotConnectedException.class,
            () -> useCase.receive(disconnected.id(), "wamid-1", "+5511888888888", "oi"));
    }
}
