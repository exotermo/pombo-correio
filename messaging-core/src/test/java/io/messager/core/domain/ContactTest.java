package io.messager.core.domain;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ContactTest {

    @Test
    void createBuildsValidContact() {
        Contact c = Contact.create(TenantId.newId(), ChannelType.WHATSAPP, "+5511999999999");
        assertEquals("+5511999999999", c.externalId());
        assertEquals(ChannelType.WHATSAPP, c.channelType());
    }

    @Test
    void rejectsBlankExternalId() {
        assertThrows(IllegalArgumentException.class, () -> Contact.create(TenantId.newId(), ChannelType.WHATSAPP, " "));
    }

    @Test
    void createDefaultsToNotAllowed() {
        Contact c = Contact.create(TenantId.newId(), ChannelType.WHATSAPP, "+5511999999999");
        assertFalse(c.allowed());
    }

    @Test
    void allowAndBlockTogglePreservingIdentity() {
        Contact c = Contact.create(TenantId.newId(), ChannelType.WHATSAPP, "+5511999999999");
        Contact allowed = c.allow();
        assertTrue(allowed.allowed());
        assertEquals(c.id(), allowed.id());

        Contact blocked = allowed.block();
        assertFalse(blocked.allowed());
        assertEquals(c.id(), blocked.id());
    }
}
