package io.messager.core.infrastructure.whatsapp;

import io.messager.core.application.ChannelAdapter;
import io.messager.core.domain.ChannelIdentityId;
import io.messager.core.domain.ChannelType;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

// Stand-in for WhatsAppChannelAdapter (etapa W5, backed by the Baileys sidecar) — proves the
// generic registration API/flow end to end before the sidecar integration exists. Active only
// under the "mock-whatsapp" profile so it never accidentally ships instead of the real adapter.
@Component
@Profile("mock-whatsapp")
public class MockWhatsAppAdapter implements ChannelAdapter {
    @Override
    public ChannelType channelType() {
        return ChannelType.WHATSAPP;
    }

    @Override
    public PairingInfo startPairing(ChannelIdentityId channelIdentityId) {
        return new PairingInfo("mock-qr-" + channelIdentityId.value(), null);
    }

    @Override
    public PairingInfo repairPairing(ChannelIdentityId channelIdentityId, String expectedExternalRef) {
        return new PairingInfo("mock-qr-repair-" + channelIdentityId.value(), null);
    }

    @Override
    public String sendMessage(ChannelIdentityId channelIdentityId, String to, String text) {
        return "mock-sent-" + java.util.UUID.randomUUID();
    }
}
