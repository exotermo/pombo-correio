package io.messager.core.domain;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ConversationTest {

    @Test
    void openStartsActive() {
        Conversation c = Conversation.open(TenantId.newId(), ChannelIdentityId.newId(), ContactId.newId());
        assertEquals(ConversationStatus.ACTIVE, c.status());
    }
}
