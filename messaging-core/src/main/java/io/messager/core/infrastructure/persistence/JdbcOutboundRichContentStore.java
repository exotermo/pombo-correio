package io.messager.core.infrastructure.persistence;

import io.messager.core.application.OutboundRichContentRepository;
import io.messager.core.domain.OutboundMessageId;
import io.messager.core.domain.OutboundRichContent;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcOutboundRichContentStore implements OutboundRichContentRepository {
    private final JdbcTemplate jdbc;

    public JdbcOutboundRichContentStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override
    public void save(OutboundMessageId messageId, OutboundRichContent content) {
        if (content == null || content.isEmpty()) return;
        jdbc.update("INSERT INTO messaging_core.outbound_message_rich (outbound_message_id, subject, html_content, rich_hash) VALUES (?, ?, ?, ?)",
            messageId.value(), content.subject(), content.html(), content.hash());
        int position = 0;
        for (OutboundRichContent.Attachment a : content.attachments()) {
            jdbc.update("INSERT INTO messaging_core.outbound_attachments (outbound_message_id, position, filename, content_type, size_bytes, data) VALUES (?, ?, ?, ?, ?, ?)",
                messageId.value(), position++, a.filename(), a.contentType(), a.content().length, a.content());
        }
    }

    @Override
    public Optional<OutboundRichContent> find(OutboundMessageId messageId) {
        List<String[]> head = jdbc.query("SELECT subject, html_content FROM messaging_core.outbound_message_rich WHERE outbound_message_id = ?",
            (rs, i) -> new String[]{rs.getString(1), rs.getString(2)}, messageId.value());
        if (head.isEmpty()) return Optional.empty();
        List<OutboundRichContent.Attachment> files = jdbc.query(
            "SELECT filename, content_type, data FROM messaging_core.outbound_attachments WHERE outbound_message_id = ? ORDER BY position",
            (rs, i) -> new OutboundRichContent.Attachment(rs.getString(1), rs.getString(2), rs.getBytes(3)), messageId.value());
        return Optional.of(new OutboundRichContent(head.get(0)[0], head.get(0)[1], files));
    }

    @Override
    public Optional<String> findHash(OutboundMessageId messageId) {
        return jdbc.query("SELECT rich_hash FROM messaging_core.outbound_message_rich WHERE outbound_message_id = ?",
            (rs, i) -> rs.getString(1), messageId.value()).stream().findFirst();
    }
}
