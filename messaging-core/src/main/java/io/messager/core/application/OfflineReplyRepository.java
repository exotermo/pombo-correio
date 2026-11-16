package io.messager.core.application;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/** The per-integration "consumer is down" texts, and the per-contact rate limit for the first one. */
public interface OfflineReplyRepository {
    record Texts(String offline, String dead) {
        public boolean empty() { return blank(offline) && blank(dead); }
        static boolean blank(String s) { return s == null || s.isBlank(); }
    }

    Optional<Texts> find(UUID integrationId);

    void save(UUID integrationId, String offline, String dead);

    /** Atomically claims the right to notify this contact now: true only if nothing was sent within {@code window}. */
    boolean claimNotice(UUID integrationId, String contactExternalId, Duration window);
}
