package io.messager.core.application;

import io.messager.core.domain.ChannelIdentityId;
import java.util.Optional;

// Only infrastructure reads the decrypted value; controllers never return it.
public interface ChannelCredentialRepository {
    void save(ChannelIdentityId channelId, String secretJson);
    Optional<String> find(ChannelIdentityId channelId);
    class UnavailableException extends RuntimeException { }
}
