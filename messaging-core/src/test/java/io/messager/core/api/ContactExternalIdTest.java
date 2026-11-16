package io.messager.core.api;

import static org.junit.jupiter.api.Assertions.*;

import io.messager.core.domain.ChannelType;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class ContactExternalIdTest {
    @Test void whatsappBecomesDigitsLikeTheSenders() {
        assertEquals("554184450529", ContactController.normalizeExternalId(ChannelType.WHATSAPP, "+55 (41) 8445-0529"));
        assertEquals("554184450529", ContactController.normalizeExternalId(ChannelType.WHATSAPP, "554184450529@s.whatsapp.net"));
        assertThrows(ResponseStatusException.class, () -> ContactController.normalizeExternalId(ChannelType.WHATSAPP, "abc"));
    }

    @Test void smsAndEmail() {
        assertEquals("+5541984450529", ContactController.normalizeExternalId(ChannelType.SMS, "+55 41 98445-0529"));
        assertEquals("ti@pb.com", ContactController.normalizeExternalId(ChannelType.EMAIL, " TI@PB.com "));
        assertThrows(ResponseStatusException.class, () -> ContactController.normalizeExternalId(ChannelType.EMAIL, "sem-arroba"));
    }
}
