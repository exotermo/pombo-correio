package io.messager.core.domain;

import java.util.List;
import java.util.Set;

// An image received with an inbound message (WhatsApp photo). Only images, small, and only kept for allowed contacts
// (see ReceiveInboundMessageUseCase) — a blocked contact's media is never written to the database.
public record InboundAttachment(String filename, String contentType, byte[] content) {
    public static final int MAX_BYTES = 5 * 1024 * 1024;
    public static final int MAX_PER_MESSAGE = 3;
    public static final Set<String> TYPES = Set.of("image/jpeg", "image/png", "image/webp");
    /** Stored as the message content when a photo arrives without a caption (content is NOT NULL). */
    public static final String NO_CAPTION = "[imagem]";

    public InboundAttachment {
        if (contentType == null || !TYPES.contains(contentType)) throw new IllegalArgumentException("attachment type not allowed");
        if (content == null || content.length == 0 || content.length > MAX_BYTES) throw new IllegalArgumentException("attachment size out of range");
        filename = safeName(filename, contentType);
    }

    public static void validate(List<InboundAttachment> attachments) {
        if (attachments != null && attachments.size() > MAX_PER_MESSAGE) throw new IllegalArgumentException("too many attachments");
    }

    static String safeName(String name, String type) {
        String base = name == null ? "" : name.replaceAll("[^A-Za-z0-9._-]", "_");
        while (base.startsWith(".")) base = base.substring(1);
        if (base.isBlank()) base = "imagem." + type.substring(type.indexOf('/') + 1).replace("jpeg", "jpg");
        return base.length() > 120 ? base.substring(base.length() - 120) : base;
    }
}
