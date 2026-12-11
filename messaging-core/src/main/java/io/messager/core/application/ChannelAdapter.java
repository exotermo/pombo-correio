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

    /**
     * Re-pairs the same channel (WhatsApp only, today): unlinks the current device, keeps its session aside and starts a
     * new pairing. expectedExternalRef is the account the channel had, so a different one is refused; null = no check.
     */
    default PairingInfo repairPairing(ChannelIdentityId channelIdentityId, String expectedExternalRef) {
        throw new UnsupportedOperationException("repair not supported on " + channelType());
    }

    // Sends a message through this channel's connected identity, returning the channel's own
    // id for the sent message (e.g. Baileys' message key) — used as OutboundMessage's
    // externalMessageId. Throws SendFailedException on any failure (channel not connected,
    // adapter/network error, etc.); the caller (ProcessOutboundJobUseCase) decides retry vs
    // terminal failure, this method just reports success/failure.
    String sendMessage(ChannelIdentityId channelIdentityId, String to, String text);

    // Same, with an optional subject/HTML/attachments. Channels that support them override this; the rest only ever
    // receive empty rich content (SendMessageUseCase rejects it up front) and fall back to plain text.
    default String sendMessage(ChannelIdentityId channelIdentityId, String to, String text, io.messager.core.domain.OutboundRichContent rich) {
        if (rich != null && !rich.isEmpty()) throw new SendFailedException(channelType() + " does not support subject, html or attachments");
        return sendMessage(channelIdentityId, to, text);
    }

    record PairingInfo(String qrCode, String pairingCode) { }

    class SendFailedException extends RuntimeException {
        public SendFailedException(String message, Throwable cause) { super(message, cause); }
        public SendFailedException(String message) { super(message); }
    }

    /** Edits a message this channel already sent (WhatsApp only, today). */
    default void editMessage(ChannelIdentityId channelIdentityId, String to, String externalMessageId, String text) {
        throw new UnsupportedOperationException("edit not supported on " + channelType());
    }

    /** Deletes, for everyone, a message this channel already sent (WhatsApp only, today). */
    default void deleteMessage(ChannelIdentityId channelIdentityId, String to, String externalMessageId) {
        throw new UnsupportedOperationException("delete not supported on " + channelType());
    }
}
