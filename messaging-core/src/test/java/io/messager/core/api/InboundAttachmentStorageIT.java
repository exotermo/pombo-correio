package io.messager.core.api;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.messager.core.application.ChannelIdentityRepository;
import io.messager.core.application.ContactRepository;
import io.messager.core.application.ReceiveInboundMessageUseCase;
import io.messager.core.application.TenantRepository;
import io.messager.core.domain.*;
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

/** Photos received on WhatsApp: stored only for allowed contacts, never twice for a redelivered message. */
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
class InboundAttachmentStorageIT {

    @TestConfiguration
    static class TestBeans {
        @Bean
        @ServiceConnection
        PostgreSQLContainer<?> postgresContainer() {
            return new PostgreSQLContainer<>("postgres:17-alpine");
        }
    }

    @Autowired private ChannelIdentityRepository channels;
    @Autowired private TenantRepository tenants;
    @Autowired private ContactRepository contacts;
    @Autowired private ReceiveInboundMessageUseCase receive;
    @Autowired private JdbcTemplate jdbc;

    private final InboundAttachment foto = new InboundAttachment("erro.jpg", "image/jpeg", new byte[]{(byte) 0xFF, (byte) 0xD8, 1});

    private ChannelIdentity channel() {
        TenantId tenant = tenants.save(new Tenant(TenantId.newId(), "T", "client_" + UUID.randomUUID(), "hash", Instant.now())).id();
        return channels.save(channels.save(ChannelIdentity.pendingPairing(tenant, ChannelType.WHATSAPP)).connected("5541@s.whatsapp.net"));
    }

    private int fotosDe(UUID messageId) {
        return jdbc.queryForObject("SELECT count(*) FROM messaging_core.inbound_attachments WHERE inbound_message_id = ?", Integer.class, messageId);
    }

    @Test
    void contatoPermitidoGuardaAFotoUmaVezSo() {
        ChannelIdentity ch = channel();
        Contact c = contacts.findOrCreate(ch.tenantId(), ChannelType.WHATSAPP, "554188601100");
        contacts.updateAllowed(c.id(), ch.tenantId(), true);

        var r = receive.receive(ch.id(), "wamid-foto-1", "554188601100", "", List.of(foto), true);
        assertEquals(InboundAttachment.NO_CAPTION, r.message().content());
        assertEquals(1, fotosDe(r.message().id().value()));

        var de_novo = receive.receive(ch.id(), "wamid-foto-1", "554188601100", "", List.of(foto), true);
        assertEquals(true, de_novo.duplicate());
        assertEquals(1, fotosDe(r.message().id().value()));
    }

    @Test
    void contatoBloqueadoNaoGuardaAFoto() {
        ChannelIdentity ch = channel();
        var r = receive.receive(ch.id(), "wamid-foto-2", "554199999999", "olha", List.of(foto), true);
        assertEquals("olha", r.message().content());
        assertEquals(0, fotosDe(r.message().id().value()));
    }
}
