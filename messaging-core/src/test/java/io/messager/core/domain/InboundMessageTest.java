package io.messager.core.domain;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class InboundMessageTest {

    @Test
    void receiveBuildsValidMessage() {
        InboundMessage m = InboundMessage.receive(ConversationId.newId(), "wamid-1", "oi");
        assertEquals("wamid-1", m.externalMessageId());
        assertEquals("oi", m.content());
    }

    @Test
    void rejectsBlankExternalMessageId() {
        assertThrows(IllegalArgumentException.class, () -> InboundMessage.receive(ConversationId.newId(), " ", "oi"));
    }
}
