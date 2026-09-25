package io.messager.core.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.concurrent.ConcurrentHashMap;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * HMAC-SHA256 webhook signing. Version 1 (legacy) signs the raw body; version 2 signs
 * {@code timestamp + "." + rawBody} so a captured request cannot be replayed outside the tolerance
 * window. The same class is the reference verifier that receivers (and our tests) use.
 */
public final class WebhookSignature {
    public static final String PREFIX = "sha256=";
    public static final Duration DEFAULT_TOLERANCE = Duration.ofMinutes(5);

    private WebhookSignature() { }

    public static String sign(String secret, long timestampSeconds, String body, int version) {
        String signed = version >= 2 ? timestampSeconds + "." + body : body;
        return PREFIX + hmacHex(secret, signed);
    }

    /** Result of verification; {@code reason} is a stable machine-readable string when not valid. */
    public record Verdict(boolean valid, String reason) {
        static Verdict ok() { return new Verdict(true, null); }
        static Verdict rejected(String reason) { return new Verdict(false, reason); }
    }

    /** Receivers remember webhook ids for at least the tolerance window to reject replays. */
    public interface ReplayGuard { boolean firstSeen(String webhookId, Instant now); }

    public static final class InMemoryReplayGuard implements ReplayGuard {
        private final ConcurrentHashMap<String, Instant> seen = new ConcurrentHashMap<>();
        private final Duration retention;

        public InMemoryReplayGuard(Duration retention) { this.retention = retention; }

        @Override public boolean firstSeen(String webhookId, Instant now) {
            seen.values().removeIf(at -> at.plus(retention).isBefore(now));
            return seen.putIfAbsent(webhookId, now) == null;
        }
    }

    public static Verdict verifyV2(String secret, String timestampHeader, String signatureHeader, String body, String webhookId,
                                   Duration tolerance, Instant now, ReplayGuard guard) {
        if (timestampHeader == null || signatureHeader == null) return Verdict.rejected("missing_headers");
        long timestamp;
        try { timestamp = Long.parseLong(timestampHeader.trim()); } catch (NumberFormatException e) { return Verdict.rejected("bad_timestamp"); }
        long skew = Math.abs(now.getEpochSecond() - timestamp);
        if (skew > tolerance.getSeconds()) return Verdict.rejected("timestamp_out_of_tolerance");
        String expected = sign(secret, timestamp, body, 2);
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), signatureHeader.trim().getBytes(StandardCharsets.UTF_8)))
            return Verdict.rejected("bad_signature");
        if (guard != null && webhookId != null && !guard.firstSeen(webhookId, now)) return Verdict.rejected("replay");
        return Verdict.ok();
    }

    static String hmacHex(String secret, String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) { throw new IllegalStateException("failed to compute HMAC signature", e); }
    }

}
