package io.messager.core.infrastructure.email;

import static org.junit.jupiter.api.Assertions.*;

import io.messager.core.domain.OutboundRichContent;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.Test;

class EmailComposeTest {
    private final Session session = Session.getInstance(new Properties());

    @Test void plainTextKeepsTheDefaultSubject() throws Exception {
        MimeMessage m = EmailAdapter.compose(session, "bot@pb.com", "ti@pb.com", "oi", OutboundRichContent.NONE);
        assertEquals("Mensagem do Messager", m.getSubject());
        assertEquals("oi", m.getContent());
    }

    @Test void subjectHtmlAndAttachment() throws Exception {
        var rich = new OutboundRichContent("Relatório do fogo 7\r\nBcc: x@y.com", "<h1>Fogo 7</h1>",
            List.of(new OutboundRichContent.Attachment("fogo-7.pdf", "application/pdf", "%PDF-1.4".getBytes())));
        MimeMessage m = EmailAdapter.compose(session, "bot@pb.com", "ti@pb.com", "Fogo 7 em anexo", rich);
        assertEquals("Relatório do fogo 7 Bcc: x@y.com", m.getSubject());   // no header injection through the subject
        MimeMultipart misto = (MimeMultipart) m.getContent();
        assertEquals(2, misto.getCount());
        assertTrue(misto.getContentType().startsWith("multipart/mixed"));
        assertEquals("fogo-7.pdf", misto.getBodyPart(1).getFileName());
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        m.writeTo(raw);
        String fonte = raw.toString();
        assertTrue(fonte.contains("multipart/alternative"));
        assertTrue(fonte.contains("text/html"));
    }

    @Test void htmlWithoutFilesIsAlternative() throws Exception {
        MimeMessage m = EmailAdapter.compose(session, "bot@pb.com", "ti@pb.com", "texto", new OutboundRichContent("A", "<p>b</p>", List.of()));
        assertTrue(((MimeMultipart) m.getContent()).getContentType().startsWith("multipart/alternative"));
    }
}
