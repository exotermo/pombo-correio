package io.messager.core.domain;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OutboundMessageTest {

    @Test
    void pendingStartsAsPendingWithNoExternalId() {
        OutboundMessage m = OutboundMessage.pending(ConversationId.newId(), "oi");
        assertEquals(OutboundStatus.PENDING, m.status());
        assertNull(m.externalMessageId());
    }

    @Test
    void sentSetsExternalIdAndSentAt() {
        OutboundMessage m = OutboundMessage.pending(ConversationId.newId(), "oi").queued().sent("wamid-1");
        assertEquals(OutboundStatus.SENT, m.status());
        assertEquals("wamid-1", m.externalMessageId());
        assertNotNull(m.sentAt());
    }

    @Test
    void failedPreservesContent() {
        OutboundMessage m = OutboundMessage.pending(ConversationId.newId(), "oi").queued().failed();
        assertEquals(OutboundStatus.FAILED, m.status());
        assertEquals("oi", m.content());
    }

    @Test
    void rejectsBlankContent() {
        assertThrows(IllegalArgumentException.class, () -> OutboundMessage.pending(ConversationId.newId(), " "));
    }
}
