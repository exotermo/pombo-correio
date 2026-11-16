package io.messager.core.application;

import io.messager.core.domain.InboundAttachment;
import io.messager.core.domain.InboundMessageId;
import java.util.List;

public interface InboundAttachmentRepository {
    void saveAll(InboundMessageId messageId, List<InboundAttachment> attachments);

    InboundAttachmentRepository NONE = (id, attachments) -> { };
}
