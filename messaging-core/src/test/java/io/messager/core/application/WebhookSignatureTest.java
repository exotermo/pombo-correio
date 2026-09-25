package io.messager.core.application;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class WebhookSignatureTest {
    private static final String SECRET = "whsec_test";
    private static final String BODY = "{\"eventId\":\"1\"}";
    private final Instant now = Instant.parse("2026-09-24T19:00:00Z");

    @Test void v1SignsBodyOnlyForLegacyReceivers() {
        String legacy = WebhookSignature.sign(SECRET, 1L, BODY, 1);
        assertEquals(legacy, WebhookSignature.sign(SECRET, 999999L, BODY, 1), "timestamp must not affect v1");
        assertTrue(legacy.startsWith("sha256="));
    }

    @Test void v2BindsTimestampAndBody() {
        String a = WebhookSignature.sign(SECRET, 100, BODY, 2), b = WebhookSignature.sign(SECRET, 101, BODY, 2);
        assertNotEquals(a, b);
        assertNotEquals(a, WebhookSignature.sign(SECRET, 100, BODY + " ", 2));
        assertNotEquals(a, WebhookSignature.sign(SECRET, 100, BODY, 1));
    }

    @Test void acceptsFreshValidRequest() {
        long ts = now.getEpochSecond();
        var verdict = WebhookSignature.verifyV2(SECRET, Long.toString(ts), WebhookSignature.sign(SECRET, ts, BODY, 2), BODY, "w1", Duration.ofMinutes(5), now,
            new WebhookSignature.InMemoryReplayGuard(Duration.ofMinutes(10)));
        assertTrue(verdict.valid());
    }

    @Test void rejectsTamperedBodyWrongSecretAndMissingHeaders() {
        long ts = now.getEpochSecond();
        String sig = WebhookSignature.sign(SECRET, ts, BODY, 2);
        assertEquals("bad_signature", WebhookSignature.verifyV2(SECRET, Long.toString(ts), sig, BODY + "x", null, Duration.ofMinutes(5), now, null).reason());
        assertEquals("bad_signature", WebhookSignature.verifyV2("other", Long.toString(ts), sig, BODY, null, Duration.ofMinutes(5), now, null).reason());
        assertEquals("missing_headers", WebhookSignature.verifyV2(SECRET, null, sig, BODY, null, Duration.ofMinutes(5), now, null).reason());
        assertEquals("bad_timestamp", WebhookSignature.verifyV2(SECRET, "abc", sig, BODY, null, Duration.ofMinutes(5), now, null).reason());
    }

    @Test void rejectsStaleAndFutureTimestamps() {
        long old = now.minusSeconds(3600).getEpochSecond(), future = now.plusSeconds(3600).getEpochSecond();
        assertEquals("timestamp_out_of_tolerance", WebhookSignature.verifyV2(SECRET, Long.toString(old), WebhookSignature.sign(SECRET, old, BODY, 2), BODY, null, Duration.ofMinutes(5), now, null).reason());
        assertEquals("timestamp_out_of_tolerance", WebhookSignature.verifyV2(SECRET, Long.toString(future), WebhookSignature.sign(SECRET, future, BODY, 2), BODY, null, Duration.ofMinutes(5), now, null).reason());
    }

    @Test void rejectsReplayOfTheSameWebhookId() {
        long ts = now.getEpochSecond();
        String sig = WebhookSignature.sign(SECRET, ts, BODY, 2);
        var guard = new WebhookSignature.InMemoryReplayGuard(Duration.ofMinutes(10));
        assertTrue(WebhookSignature.verifyV2(SECRET, Long.toString(ts), sig, BODY, "delivery-1", Duration.ofMinutes(5), now, guard).valid());
        var replay = WebhookSignature.verifyV2(SECRET, Long.toString(ts), sig, BODY, "delivery-1", Duration.ofMinutes(5), now, guard);
        assertFalse(replay.valid());
        assertEquals("replay", replay.reason());
        assertTrue(WebhookSignature.verifyV2(SECRET, Long.toString(ts), sig, BODY, "delivery-2", Duration.ofMinutes(5), now, guard).valid());
    }
}
