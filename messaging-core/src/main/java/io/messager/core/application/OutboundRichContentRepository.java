package io.messager.core.application;

import io.messager.core.domain.OutboundMessageId;
import io.messager.core.domain.OutboundRichContent;
import java.util.Optional;

/** Subject, HTML and attachments of an outbound message (only stored when the message has them). */
public interface OutboundRichContentRepository {
    void save(OutboundMessageId messageId, OutboundRichContent content);

    Optional<OutboundRichContent> find(OutboundMessageId messageId);

    /** Just the fingerprint, for idempotency checks without loading the files. */
    Optional<String> findHash(OutboundMessageId messageId);
}
