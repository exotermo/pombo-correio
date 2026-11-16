package io.messager.core.api;

import static org.junit.jupiter.api.Assertions.*;

import io.messager.core.application.*;
import io.messager.core.domain.*;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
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

/** V17: per-contact window for the "consumer is down" notice, and sent_at kept and returned. */
@SpringBootTest
@ActiveProfiles("mock-whatsapp")
@Testcontainers
@TestPropertySource(properties = {
    "messaging.jwt.secret=test-secret-at-least-32-bytes-long-000000",
    "messaging.jwt.issuer=test-issuer",
    "messaging.jwt.audience=test-audience",
    "messaging.admin.token=test-admin-token",
    "spring.jpa.properties.hibernate.default_schema=messaging_core"
})
class OfflineReplyAndSentAtIT {

    @TestConfiguration
    static class TestBeans {
        @Bean
        @ServiceConnection
        PostgreSQLContainer<?> postgresContainer() {
            return new PostgreSQLContainer<>("postgres:17-alpine");
        }
    }

    @Autowired private TenantRepository tenants;
    @Autowired private ChannelIdentityRepository channels;
    @Autowired private ReceiveInboundMessageUseCase receive;
    @Autowired private OfflineReplyRepository offline;
    @Autowired private JdbcTemplate jdbc;

    private TenantId tenant() {
        return tenants.save(new Tenant(TenantId.newId(), "T", "client_" + UUID.randomUUID(), "hash", Instant.now())).id();
    }

    private UUID integracao(TenantId t) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO messaging_core.integrations (id, tenant_id, slug, name, integration_type, status, client_id, created_at, updated_at) "
            + "VALUES (?, ?, ?, 'menu', 'CUSTOM', 'ACTIVE', ?, now(), now())", id, t.value(), "menu-" + id, "c-" + id);
        return id;
    }

    @Test
    void textosEJanelaDeDezMinutosPorContato() {
        UUID i = integracao(tenant());
        assertTrue(offline.find(i).orElseThrow().empty());
        offline.save(i, "reiniciando", null);
        assertEquals("reiniciando", offline.find(i).orElseThrow().offline());
        assertTrue(offline.claimNotice(i, "554188601100", Duration.ofMinutes(10)));
        assertFalse(offline.claimNotice(i, "554188601100", Duration.ofMinutes(10)));
        assertTrue(offline.claimNotice(i, "554199999999", Duration.ofMinutes(10)));
        assertTrue(offline.claimNotice(i, "554188601100", Duration.ZERO));
    }

    @Test
    void sentAtFicaGuardado() {
        TenantId t = tenant();
        ChannelIdentity ch = channels.save(channels.save(ChannelIdentity.pendingPairing(t, ChannelType.WHATSAPP)).connected("5541@s.whatsapp.net"));
        Instant enviada = Instant.parse("2026-11-11T12:00:00Z");
        var r = receive.receive(ch.id(), "wamid-atrasada", "554188601100", "/menu", List.of(), enviada, true);
        assertEquals(enviada, r.message().sentAt());
    }
}
