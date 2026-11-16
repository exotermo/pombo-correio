package io.messager.core.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

/**
 * Optional parts of an outbound message beyond its text: an e-mail subject, an HTML body and file attachments.
 * E-mail uses all three; WhatsApp only the attachments (documents, or a playable video for video/mp4; the text as the caption
 * of the first);
 * other channels reject them. Kept apart from {@link OutboundMessage} so the plain-text path is untouched.
 */
public record OutboundRichContent(String subject, String html, List<Attachment> attachments) {
    public static final int MAX_ATTACHMENTS = 10;
    public static final long MAX_TOTAL_BYTES = 16L * 1024 * 1024;   // WhatsApp's own ceiling for a video
    public static final Set<String> ALLOWED_TYPES = Set.of("application/pdf", "image/png", "image/jpeg", "text/csv", "video/mp4");

    public record Attachment(String filename, String contentType, byte[] content) {
        public Attachment {
            if (filename == null || filename.isBlank() || filename.length() > 200 || filename.contains("/") || filename.contains("\\"))
                throw new IllegalArgumentException("attachment filename must be 1-200 chars without path separators");
            if (contentType == null || !ALLOWED_TYPES.contains(contentType.toLowerCase()))
                throw new IllegalArgumentException("attachment type must be one of " + ALLOWED_TYPES);
            if (content == null || content.length == 0) throw new IllegalArgumentException("attachment is empty");
        }
    }

    public OutboundRichContent {
        attachments = attachments == null ? List.of() : List.copyOf(attachments);
        if (attachments.size() > MAX_ATTACHMENTS) throw new IllegalArgumentException("at most " + MAX_ATTACHMENTS + " attachments");
        long total = attachments.stream().mapToLong(a -> a.content().length).sum();
        if (total > MAX_TOTAL_BYTES) throw new IllegalArgumentException("attachments exceed 16 MB in total");
        if (subject != null && subject.length() > 998) throw new IllegalArgumentException("subject must be at most 998 characters");
    }

    public static final OutboundRichContent NONE = new OutboundRichContent(null, null, List.of());

    public boolean isEmpty() {
        return (subject == null || subject.isBlank()) && (html == null || html.isBlank()) && attachments.isEmpty();
    }

    /** Stable fingerprint, so an idempotent replay with different subject/html/files is rejected like different text. */
    public String hash() {
        try {
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            d.update(("s:" + (subject == null ? "" : subject) + "\nh:" + (html == null ? "" : html)).getBytes(StandardCharsets.UTF_8));
            for (Attachment a : attachments) {
                d.update(("\na:" + a.filename() + "|" + a.contentType() + "|").getBytes(StandardCharsets.UTF_8));
                d.update(MessageDigest.getInstance("SHA-256").digest(a.content()));
            }
            return HexFormat.of().formatHex(d.digest());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
