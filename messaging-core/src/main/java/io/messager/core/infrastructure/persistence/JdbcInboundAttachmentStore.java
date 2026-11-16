package io.messager.core.infrastructure.persistence;

import io.messager.core.application.InboundAttachmentRepository;
import io.messager.core.domain.InboundAttachment;
import io.messager.core.domain.InboundMessageId;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcInboundAttachmentStore implements InboundAttachmentRepository {
    private final JdbcTemplate jdbc;

    public JdbcInboundAttachmentStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override
    public void saveAll(InboundMessageId messageId, List<InboundAttachment> attachments) {
        int position = 0;
        for (InboundAttachment a : attachments) {
            jdbc.update("INSERT INTO messaging_core.inbound_attachments (inbound_message_id, position, filename, content_type, size_bytes, data) VALUES (?, ?, ?, ?, ?, ?)",
                messageId.value(), position++, a.filename(), a.contentType(), a.content().length, a.content());
        }
    }
}
