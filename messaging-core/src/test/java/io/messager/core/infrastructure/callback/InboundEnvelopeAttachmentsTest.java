package io.messager.core.infrastructure.callback;

import static org.junit.jupiter.api.Assertions.*;

import io.messager.core.domain.*;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class InboundEnvelopeAttachmentsTest {
    private final TenantId tenant = TenantId.newId();
    private final ChannelIdentity channel = ChannelIdentity.pendingPairing(tenant, ChannelType.WHATSAPP).connected("5541@s.whatsapp.net");
    private final Contact contact = Contact.create(tenant, ChannelType.WHATSAPP, "554188601100");
    private final InboundMessage message = InboundMessage.receive(ConversationId.newId(), "wamid-1", "foto do erro");
    private final InboundAttachment foto = new InboundAttachment("x.jpg", "image/jpeg", new byte[]{1, 2, 3});

    @Test
    @SuppressWarnings("unchecked")
    void corpoEntregueLevaAImagemEmBase64() {
        var body = JdbcCallbackEventPublisher.envelope(UUID.randomUUID(), tenant.value(), UUID.randomUUID(), "r", channel, contact, message, true, List.of(foto));
        var msg = (Map<String, Object>) body.get("message");
        var files = (List<Map<String, Object>>) msg.get("attachments");
        assertEquals(1, files.size());
        assertEquals("image/jpeg", files.get(0).get("contentType"));
        assertEquals("AQID", files.get(0).get("contentBase64"));
        assertEquals(3, files.get(0).get("size"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void eventoPersistidoNuncaGuardaConteudo() {
        var body = JdbcCallbackEventPublisher.envelope(UUID.randomUUID(), tenant.value(), null, "r", channel, contact, message, false, List.of(foto));
        var msg = (Map<String, Object>) body.get("message");
        assertFalse(msg.containsKey("text"));
        assertFalse(msg.containsKey("attachments"));
    }

    @Test
    void semImagemNaoTemCampo() {
        var body = JdbcCallbackEventPublisher.envelope(UUID.randomUUID(), tenant.value(), null, "r", channel, contact, message, true, List.of());
        assertFalse(((Map<?, ?>) body.get("message")).containsKey("attachments"));
    }
}
