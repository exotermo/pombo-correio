package io.messager.core.infrastructure.security;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Component;

/** Fail closed when stored channel credentials cannot be decrypted after a restart. */
@Component
public class ChannelCredentialStartupCheck implements ApplicationRunner {
    private final JdbcTemplate jdbc;
    private final ChannelCredentialCipher cipher;

    public ChannelCredentialStartupCheck(JdbcTemplate jdbc,ChannelCredentialCipher cipher) {
        this.jdbc=jdbc; this.cipher=cipher;
    }

    @Override public void run(ApplicationArguments arguments) {
        Boolean hasCredentials=jdbc.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM messaging_core.channel_credentials)",Boolean.class);
        if(!Boolean.TRUE.equals(hasCredentials)) return; // WhatsApp-only deployment.
        if(!cipher.configured()) throw new IllegalStateException(
            "channel credentials exist but MESSAGING_CHANNEL_CREDENTIAL_KEY is not configured");
        jdbc.query("SELECT config_encrypted FROM messaging_core.channel_credentials",(RowCallbackHandler) rs -> {
            try { cipher.decrypt(rs.getBytes(1)); }
            catch(RuntimeException exception) {
                // Never include ciphertext, key material, or a provider token in startup logs.
                throw new IllegalStateException("stored channel credentials cannot be decrypted with the configured key");
            }
        });
    }
}
