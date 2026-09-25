package io.messager.core.application;

import io.messager.core.domain.ChannelIdentity;
import io.messager.core.domain.Contact;
import io.messager.core.domain.InboundMessage;

// Persists the event, then enqueues a durable, retried delivery (see CallbackDeliveryRepository) to every
// subscription of the tenant — never a fire-and-forget HTTP call from inside the request/event handler itself.
public interface CallbackEventPublisher {
    void publishInboundMessage(ChannelIdentity channel, Contact contact, InboundMessage message);
}
