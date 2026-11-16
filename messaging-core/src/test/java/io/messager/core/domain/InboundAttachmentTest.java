package io.messager.core.domain;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Collections;
import org.junit.jupiter.api.Test;

class InboundAttachmentTest {
    @Test
    void soImagemPequena() {
        assertDoesNotThrow(() -> new InboundAttachment("a.png", "image/png", new byte[10]));
        assertThrows(IllegalArgumentException.class, () -> new InboundAttachment("a.pdf", "application/pdf", new byte[10]));
        assertThrows(IllegalArgumentException.class, () -> new InboundAttachment("a.jpg", "image/jpeg", new byte[InboundAttachment.MAX_BYTES + 1]));
        assertThrows(IllegalArgumentException.class, () -> new InboundAttachment("a.jpg", "image/jpeg", new byte[0]));
    }

    @Test
    void nomeSemCaminhoNemVazio() {
        assertEquals("_.._etc_passwd", new InboundAttachment("/../etc/passwd", "image/jpeg", new byte[1]).filename());
        assertEquals("imagem.jpg", new InboundAttachment(null, "image/jpeg", new byte[1]).filename());
        assertEquals("imagem.webp", new InboundAttachment("...", "image/webp", new byte[1]).filename());
    }

    @Test
    void noMaximoTresPorMensagem() {
        var f = new InboundAttachment("a.png", "image/png", new byte[1]);
        assertDoesNotThrow(() -> InboundAttachment.validate(Collections.nCopies(3, f)));
        assertThrows(IllegalArgumentException.class, () -> InboundAttachment.validate(Collections.nCopies(4, f)));
    }
}
