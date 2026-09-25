package io.messager.core.domain;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CallbackDeliveryTest {

    @Test
    void pendingStartsAsPendingWithZeroAttempts() {
        CallbackDelivery delivery = CallbackDelivery.pending(CallbackSubscriptionId.newId(), "inbound_message", "{}");
        assertEquals(JobStatus.PENDING, delivery.status());
        assertEquals(0, delivery.attempt());
        assertEquals(CallbackDelivery.DEFAULT_MAX_ATTEMPTS, delivery.maxAttempts());
        assertEquals("inbound_message", delivery.eventType());
    }
}
