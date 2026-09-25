package io.messager.core.application;

import io.messager.core.domain.ChannelIdentity;
import io.messager.core.domain.ChannelType;
import io.messager.core.domain.TenantId;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.springframework.transaction.annotation.Transactional;

public class RegisterChannelUseCase {
    private final ChannelIdentityRepository channels;
    private final ChannelAdapterRegistry adapters;
    private final ChannelCredentialRepository credentials;
    private final ObjectMapper json;

    public RegisterChannelUseCase(ChannelIdentityRepository channels, ChannelAdapterRegistry adapters, ChannelCredentialRepository credentials, ObjectMapper json) {
        this.channels = channels;
        this.adapters = adapters;
        this.credentials = credentials;
        this.json = json;
    }

    public Result register(TenantId tenantId, ChannelType channelType) {
        return register(tenantId,channelType,null,Map.of());
    }

    public Result register(TenantId tenantId, ChannelType channelType, String botToken) {
        return register(tenantId,channelType,botToken,Map.of());
    }

    @Transactional
    public Result register(TenantId tenantId, ChannelType channelType, String botToken, Map<String,String> config) {
        if (channelType==null) throw new IllegalArgumentException("channelType is required");
        if (config==null) config=Map.of();
        if(channelType==ChannelType.TELEGRAM && (botToken==null || botToken.isBlank())) throw new IllegalArgumentException("botToken is required for Telegram");
        if(channelType!=ChannelType.TELEGRAM && botToken!=null) throw new IllegalArgumentException("botToken is only supported for Telegram");
        ChannelRegistrationConfig.validate(channelType,config);
        ChannelAdapter adapter = adapters.get(channelType);
        ChannelIdentity identity = channels.save(ChannelIdentity.pendingPairing(tenantId, channelType));
        if(botToken!=null) credentials.save(identity.id(),botToken);
        if(!config.isEmpty()) {
            try { credentials.save(identity.id(),json.writeValueAsString(config)); }
            catch(JsonProcessingException exception) { throw new IllegalArgumentException("invalid channel config"); }
        }
        ChannelAdapter.PairingInfo pairingInfo = adapter.startPairing(identity.id());
        String externalRef=adapter.connectedExternalRef(identity.id());
        if(externalRef!=null) identity=channels.save(identity.connected(externalRef));
        return new Result(identity, pairingInfo);
    }

    public record Result(ChannelIdentity channelIdentity, ChannelAdapter.PairingInfo pairingInfo) { }
}
