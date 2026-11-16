package io.messager.core.domain;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class OutboundRichContentTest {
    private static OutboundRichContent.Attachment pdf(String name, byte[] content) {
        return new OutboundRichContent.Attachment(name, "application/pdf", content);
    }

    @Test void limitsTypeNameCountAndSize() {
        assertThrows(IllegalArgumentException.class, () -> new OutboundRichContent.Attachment("a.exe", "application/x-msdownload", new byte[]{1}));
        assertThrows(IllegalArgumentException.class, () -> pdf("../etc/passwd", new byte[]{1}));
        assertThrows(IllegalArgumentException.class, () -> pdf("vazio.pdf", new byte[0]));
        byte[] grande = new byte[(int) (OutboundRichContent.MAX_TOTAL_BYTES / 2) + 1];
        assertThrows(IllegalArgumentException.class, () -> new OutboundRichContent(null, null, List.of(pdf("a.pdf", grande), pdf("b.pdf", grande))));
        assertTrue(OutboundRichContent.NONE.isEmpty());
    }

    @Test void hashChangesWithSubjectHtmlOrFiles() {
        var a = new OutboundRichContent("Fogo 1", "<p>x</p>", List.of(pdf("f.pdf", new byte[]{1, 2})));
        assertEquals(a.hash(), new OutboundRichContent("Fogo 1", "<p>x</p>", List.of(pdf("f.pdf", new byte[]{1, 2}))).hash());
        assertNotEquals(a.hash(), new OutboundRichContent("Fogo 2", "<p>x</p>", List.of(pdf("f.pdf", new byte[]{1, 2}))).hash());
        assertNotEquals(a.hash(), new OutboundRichContent("Fogo 1", "<p>x</p>", List.of(pdf("f.pdf", new byte[]{1, 3}))).hash());
    }
}
