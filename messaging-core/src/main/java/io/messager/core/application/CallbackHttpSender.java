package io.messager.core.application;

/**
 * Delivers one webhook attempt over HTTP. Implementations must apply strict timeouts, never follow redirects,
 * never read or return the response body, and throw {@link SendFailedException} (with a sanitized message) on
 * anything but a 2xx.
 */
public interface CallbackHttpSender {
    Result send(Request request);

    record Request(String url, String secret, String payload, String webhookId, int attempt, long timestampSeconds,
                   String requestId, int contractVersion, String eventType) { }

    record Result(int statusCode, long durationMs) { }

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
