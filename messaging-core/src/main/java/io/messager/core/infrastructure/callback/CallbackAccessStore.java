package io.messager.core.infrastructure.callback;

import io.messager.core.infrastructure.security.ChannelCredentialCipher;
import java.net.URI;
import java.net.http.HttpRequest;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Secrets never leave the server after registration and are bound to a callback and exact URL. */
@Component
public class CallbackAccessStore {
    private final JdbcTemplate db;
    private final ChannelCredentialCipher cipher;
    public CallbackAccessStore(JdbcTemplate db, ChannelCredentialCipher cipher) { this.db=db; this.cipher=cipher; }
    public void put(UUID callbackId, String url, String id, String secret) {
        URI uri=URI.create(url);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost()==null || uri.getUserInfo()!=null)
            throw new IllegalArgumentException("Cloudflare Access requires an HTTPS callback URL");
        if (!cipher.configured()) throw new IllegalStateException("Credential encryption key is not configured");
        if (id==null || secret==null || id.isBlank() || secret.isBlank() || id.length()>512 || secret.length()>512 ||
                id.chars().anyMatch(Character::isISOControl) || secret.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("Invalid Cloudflare credentials");
        db.update("""
            INSERT INTO messaging_core.callback_access_credentials(callback_id,bound_url,client_id_encrypted,client_secret_encrypted)
            VALUES(?,?,?,?) ON CONFLICT(callback_id) DO UPDATE SET bound_url=excluded.bound_url,
            client_id_encrypted=excluded.client_id_encrypted,client_secret_encrypted=excluded.client_secret_encrypted,updated_at=now()
            """,callbackId,url,cipher.encrypt(id),cipher.encrypt(secret));
    }
    public void remove(UUID callbackId) { db.update("DELETE FROM messaging_core.callback_access_credentials WHERE callback_id=?",callbackId); }
    public boolean addHeaders(UUID callbackId, URI uri, HttpRequest.Builder request) {
        if (callbackId==null) return false;
        Boolean found = db.query("SELECT bound_url,client_id_encrypted,client_secret_encrypted FROM messaging_core.callback_access_credentials WHERE callback_id=?",
            rs -> { if (!rs.next()) return false;
                if (!URI.create(rs.getString(1)).equals(uri)) throw new IllegalStateException("Callback destination changed; reconfigure Access credentials");
                request.header("CF-Access-Client-Id",cipher.decrypt(rs.getBytes(2)));
                request.header("CF-Access-Client-Secret",cipher.decrypt(rs.getBytes(3)));
                return true; },callbackId);
        return Boolean.TRUE.equals(found);
    }
}
