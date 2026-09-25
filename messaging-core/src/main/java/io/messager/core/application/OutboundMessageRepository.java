package io.messager.core.application;

import io.messager.core.domain.ConversationId;
import io.messager.core.domain.ChannelIdentityId;
import io.messager.core.domain.TenantId;
import io.messager.core.domain.OutboundMessage;
import io.messager.core.domain.OutboundMessageId;
import java.time.Duration;
import java.util.Optional;

public interface OutboundMessageRepository {
    OutboundMessage insert(OutboundMessage message);
    Optional<OutboundMessage> findById(OutboundMessageId id);
    Optional<OutboundMessage> findByIdForTenant(OutboundMessageId id,TenantId tenantId);
    /** Idempotency keys are scoped to the tenant: another tenant reusing the same key must never see or collide with this message. */
    Optional<OutboundMessage> findByClientMessageId(TenantId tenantId, String clientMessageId);

    // Used by the W8 anti-spam rate limit: how many outbound messages were created for this
    // conversation within the trailing window, counted at send time.
    int countRecentByConversation(ConversationId conversationId, Duration window);
    int countRecentByChannel(ChannelIdentityId channelId, Duration window);

    // Version-checked write (WHERE id=? AND version=?) — same optimistic-lock shape used
    // throughout this codebase (ChannelIdentity, etc.). Throws ErrOptimisticLock-equivalent
    // (OptimisticLockException) on a lost race.
    OutboundMessage update(OutboundMessage message);

    class OptimisticLockException extends RuntimeException {
        public OptimisticLockException() { super("optimistic lock conflict"); }
    }
}
