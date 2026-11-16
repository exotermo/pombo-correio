package io.messager.core.infrastructure.persistence;

import io.messager.core.application.OfflineReplyRepository;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcOfflineReplyStore implements OfflineReplyRepository {
    private final JdbcTemplate jdbc;

    public JdbcOfflineReplyStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override
    public Optional<Texts> find(UUID integrationId) {
        return jdbc.query("SELECT offline_reply_text, dead_reply_text FROM messaging_core.integrations WHERE id = ?",
            (rs, i) -> new Texts(rs.getString(1), rs.getString(2)), integrationId).stream().findFirst();
    }

    @Override
    public void save(UUID integrationId, String offline, String dead) {
        jdbc.update("UPDATE messaging_core.integrations SET offline_reply_text = ?, dead_reply_text = ?, updated_at = now() WHERE id = ?",
            offline, dead, integrationId);
    }

    @Override
    public boolean claimNotice(UUID integrationId, String contactExternalId, Duration window) {
        // insert, or move last_sent_at forward only when the window has passed — one statement, no race between workers
        return jdbc.update("""
            INSERT INTO messaging_core.callback_offline_notices (integration_id, contact_external_id, last_sent_at) VALUES (?, ?, now())
            ON CONFLICT (integration_id, contact_external_id) DO UPDATE SET last_sent_at = now()
             WHERE callback_offline_notices.last_sent_at < now() - make_interval(secs => ?)
            """, integrationId, contactExternalId, (double) window.toSeconds()) == 1;
    }
}
