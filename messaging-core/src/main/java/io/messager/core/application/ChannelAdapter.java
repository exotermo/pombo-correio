package io.messager.core.application;

import io.messager.core.domain.ChannelIdentityId;
import io.messager.core.domain.ChannelType;

// One implementation per ChannelType — WhatsAppChannelAdapter (W5, backed by the Baileys
// sidecar) is the first and only one today. A mock implementation stands in for it here (W3)
// so the generic registration API/flow is provable before the sidecar exists.
public interface ChannelAdapter {
    ChannelType channelType();

    PairingInfo startPairing(ChannelIdentityId channelIdentityId);

    default PairingInfo pairingInfo(ChannelIdentityId channelIdentityId) { return null; }

    default String connectedExternalRef(ChannelIdentityId channelIdentityId) { return null; }

    // Sends a message through this channel's connected identity, returning the channel's own
    // id for the sent message (e.g. Baileys' message key) — used as OutboundMessage's
    // externalMessageId. Throws SendFailedException on any failure (channel not connected,
    // adapter/network error, etc.); the caller (ProcessOutboundJobUseCase) decides retry vs
    // terminal failure, this method just reports success/failure.
    String sendMessage(ChannelIdentityId channelIdentityId, String to, String text);

    record PairingInfo(String qrCode, String pairingCode) { }

    class SendFailedException extends RuntimeException {
        public SendFailedException(String message, Throwable cause) { super(message, cause); }
        public SendFailedException(String message) { super(message); }
    }
}
