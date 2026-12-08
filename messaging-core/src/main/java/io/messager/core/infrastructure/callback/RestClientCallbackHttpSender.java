package io.messager.core.infrastructure.callback;

import io.messager.core.application.CallbackHttpSender;
import io.messager.core.application.WebhookSignature;
import io.messager.core.application.WebhookUrlPolicy;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Sends one signed webhook attempt. Redirects are never followed (SSRF), connect/read timeouts are strict, the
 * destination is re-validated at send time (DNS rebinding) and the response body is discarded unread — except a 2xx
 * answer to a v2 MESSAGE_RECEIVED, of which at most {@link CallbackHttpSender#MAX_REPLY_BODY} bytes are kept. The
 * signature covers the exact bytes sent. Failure messages contain the status or outcome only — never the URL or body.
 */
@Component
public class RestClientCallbackHttpSender implements CallbackHttpSender {
    private final HttpClient client;
    private final Duration requestTimeout;
    private final WebhookUrlPolicy urlPolicy;
    private final CallbackCloudflareAccess cloudflare;

    public RestClientCallbackHttpSender(@Value("${messaging.webhooks.connect-timeout-ms:5000}") long connectTimeoutMs,
                                        @Value("${messaging.webhooks.request-timeout-ms:10000}") long requestTimeoutMs,
                                        WebhookUrlPolicy urlPolicy,
                                        @Value("${MESSAGING_CALLBACK_CF_URL:}") String accessUrl,
                                        @Value("${MESSAGING_CALLBACK_CF_CLIENT_ID:}") String accessId,
                                        @Value("${MESSAGING_CALLBACK_CF_CLIENT_SECRET:}") String accessSecret) {
        this.client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofMillis(connectTimeoutMs)).build();
        this.requestTimeout = Duration.ofMillis(requestTimeoutMs);
        this.urlPolicy = urlPolicy;
        this.cloudflare = new CallbackCloudflareAccess(accessUrl, accessId, accessSecret);
    }

    @Override
    public Result send(Request request) {
        long started = System.nanoTime();
        try {
            URI uri = URI.create(request.url());
            try { urlPolicy.assertReachableTarget(uri.getHost()); }
            catch (RuntimeException blocked) { throw new SendFailedException("destination address is not allowed", Outcome.BLOCKED, null, elapsed(started)); }
            var builder = HttpRequest.newBuilder(uri).timeout(requestTimeout)
                .header("Content-Type", "application/json")
                .header("User-Agent", "messager-webhooks/1")
                .header("X-Request-Id", request.requestId())
                .header("X-Webhook-Id", request.webhookId())
                .header("X-Webhook-Timestamp", Long.toString(request.timestampSeconds()))
                .header("X-Webhook-Attempt", Integer.toString(request.attempt()))
                .header("X-Webhook-Event", request.eventType())
                .header("X-Signature", WebhookSignature.sign(request.secret(), request.timestampSeconds(), request.payload(), request.contractVersion()))
                .POST(HttpRequest.BodyPublishers.ofString(request.payload()));
            cloudflare.addHeaders(uri, builder);
            boolean mayReply = request.contractVersion() >= 2 && "MESSAGE_RECEIVED".equals(request.eventType());
            HttpResponse<java.io.InputStream> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
            int status = response.statusCode();
            String body = null;
            try (java.io.InputStream in = response.body()) {
                if (mayReply && status >= 200 && status < 300) {
                    byte[] bytes = in.readNBytes(MAX_REPLY_BODY);
                    body = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
                }
            }
            long duration = elapsed(started);
            if (status >= 200 && status < 300) return new Result(status, duration, body);
            throw new SendFailedException("receiver answered HTTP " + status, Outcome.HTTP_ERROR, status, duration);
        } catch (SendFailedException e) {
            throw e;
        } catch (HttpTimeoutException e) {
            throw new SendFailedException("request timed out", Outcome.TIMEOUT, null, elapsed(started));
        } catch (IOException e) {
            throw new SendFailedException("network error: " + e.getClass().getSimpleName(), Outcome.NETWORK_ERROR, null, elapsed(started));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SendFailedException("interrupted", Outcome.NETWORK_ERROR, null, elapsed(started));
        } catch (RuntimeException e) {
            throw new SendFailedException("request could not be built: " + e.getClass().getSimpleName(), Outcome.NETWORK_ERROR, null, elapsed(started));
        }
    }

    private static long elapsed(long startedNanos) { return (System.nanoTime() - startedNanos) / 1_000_000; }
}
