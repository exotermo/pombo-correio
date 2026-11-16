package io.messager.core.application;

import static org.junit.jupiter.api.Assertions.*;

import io.messager.core.domain.ChannelType;
import io.messager.core.domain.OutboundRichContent;
import java.util.List;
import org.junit.jupiter.api.Test;

class SendMessageRichContentTest {
    private static final OutboundRichContent ARQUIVO =
        new OutboundRichContent(null, null, List.of(new OutboundRichContent.Attachment("f.pdf", "application/pdf", new byte[]{1})));
    private static final OutboundRichContent ASSUNTO = new OutboundRichContent("Assunto", "<p>oi</p>", List.of());

    @Test void emailTakesEverything() {
        assertDoesNotThrow(() -> SendMessageUseCase.validateRichFor(ChannelType.EMAIL, ASSUNTO));
        assertDoesNotThrow(() -> SendMessageUseCase.validateRichFor(ChannelType.EMAIL, ARQUIVO));
    }

    @Test void whatsappTakesOnlyFiles() {
        assertDoesNotThrow(() -> SendMessageUseCase.validateRichFor(ChannelType.WHATSAPP, ARQUIVO));
        assertThrows(IllegalArgumentException.class, () -> SendMessageUseCase.validateRichFor(ChannelType.WHATSAPP, ASSUNTO));
    }

    @Test void otherChannelsTakeNothing() {
        assertThrows(IllegalArgumentException.class, () -> SendMessageUseCase.validateRichFor(ChannelType.SMS, ARQUIVO));
        assertThrows(IllegalArgumentException.class, () -> SendMessageUseCase.validateRichFor(ChannelType.DISCORD, ASSUNTO));
        assertDoesNotThrow(() -> SendMessageUseCase.validateRichFor(ChannelType.DISCORD, OutboundRichContent.NONE));
    }
}
