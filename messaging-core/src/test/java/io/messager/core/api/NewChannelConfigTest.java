package io.messager.core.api;

import static org.junit.jupiter.api.Assertions.*;

import io.messager.core.application.ChannelRegistrationConfig;
import io.messager.core.domain.ChannelType;
import java.util.Map;
import org.junit.jupiter.api.Test;

class NewChannelConfigTest {
    @Test void rejectsUnknownAndMissingSecrets() {
        assertThrows(IllegalArgumentException.class,() -> ChannelRegistrationConfig.validate(ChannelType.DISCORD,Map.of("botToken","secret")));
        assertThrows(IllegalArgumentException.class,() -> ChannelRegistrationConfig.validate(ChannelType.WHATSAPP,Map.of("botToken","secret")));
        assertThrows(IllegalArgumentException.class,() -> ChannelRegistrationConfig.validate(ChannelType.SMS,
            Map.of("accountSid","AC"+"a".repeat(32),"authToken","b".repeat(32),"fromNumber","12345")));
    }
    @Test void acceptsExplicitDiscordAndSmsConfiguration() {
        assertDoesNotThrow(() -> ChannelRegistrationConfig.validate(ChannelType.DISCORD,
            Map.of("botToken","not-real-token","guildId","123456789012345678","channelId","223456789012345678")));
        assertDoesNotThrow(() -> ChannelRegistrationConfig.validate(ChannelType.SMS,
            Map.of("accountSid","AC"+"a".repeat(32),"authToken","b".repeat(32),"fromNumber","+15551234567")));
    }
}
