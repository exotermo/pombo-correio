package io.messager.core.application;

/**
 * Delivers one webhook attempt over HTTP. Implementations must apply strict timeouts, never follow redirects, and throw
 * {@link SendFailedException} (with a sanitized message) on anything but a 2xx. The response body is discarded, EXCEPT
 * for a 2xx answer to a v2 MESSAGE_RECEIVED: then at most {@link #MAX_REPLY_BODY} bytes are returned in
 * {@link Result#body()} (the consumer may ask for an immediate reply to the sender — see OfflineNoticeService#reply).
 */
public interface CallbackHttpSender {
    Result send(Request request);

    record Request(String url, String secret, String payload, String webhookId, int attempt, long timestampSeconds,
                   String requestId, int contractVersion, String eventType, java.util.UUID callbackId) {
        public Request(String url, String secret, String payload, String webhookId, int attempt, long timestampSeconds,
                       String requestId, int contractVersion, String eventType) {
            this(url,secret,payload,webhookId,attempt,timestampSeconds,requestId,contractVersion,eventType,null);
        }
    }

    int MAX_REPLY_BODY = 4096;

    /** {@code body}: only for a 2xx answer to a v2 MESSAGE_RECEIVED (bounded); null otherwise. */
    record Result(int statusCode, long durationMs, String body) {
        public Result(int statusCode, long durationMs) { this(statusCode, durationMs, null); }
    }

    enum Outcome { HTTP_ERROR, TIMEOUT, NETWORK_ERROR, BLOCKED }

    class SendFailedException extends RuntimeException {
        private final Outcome outcome;
        private final Integer statusCode;
        private final long durationMs;

        public SendFailedException(String message, Outcome outcome, Integer statusCode, long durationMs) {
            super(message);
            this.outcome = outcome; this.statusCode = statusCode; this.durationMs = durationMs;
        }
        public Outcome outcome() { return outcome; }
        public Integer statusCode() { return statusCode; }
        public long durationMs() { return durationMs; }
    }
}
