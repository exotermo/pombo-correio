package io.messager.core.infrastructure.persistence;

import io.messager.core.application.ChannelCredentialRepository;
import io.messager.core.domain.ChannelIdentityId;
import io.messager.core.infrastructure.security.ChannelCredentialCipher;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcChannelCredentialStore implements ChannelCredentialRepository {
    private final JdbcTemplate jdbc; private final ChannelCredentialCipher cipher;
    public JdbcChannelCredentialStore(JdbcTemplate jdbc, ChannelCredentialCipher cipher) { this.jdbc=jdbc; this.cipher=cipher; }
    public void save(ChannelIdentityId id,String json) {
        if(!cipher.configured()) throw new UnavailableException();
        jdbc.update("INSERT INTO messaging_core.channel_credentials(channel_identity_id,config_encrypted) VALUES (?,?) ON CONFLICT (channel_identity_id) DO UPDATE SET config_encrypted=EXCLUDED.config_encrypted,updated_at=now()",id.value(),cipher.encrypt(json));
    }
    public Optional<String> find(ChannelIdentityId id) {
        if(!cipher.configured()) throw new UnavailableException();
        return jdbc.query("SELECT config_encrypted FROM messaging_core.channel_credentials WHERE channel_identity_id=?",(rs,row)->cipher.decrypt(rs.getBytes(1)),id.value()).stream().findFirst();
    }
}
