package io.messager.core.api;

import io.messager.core.application.ApiProblem;
import io.messager.core.application.CallbackDeliveryRepository;
import io.messager.core.application.CallbackSubscriptionRepository;
import io.messager.core.application.CallbackUseCase;
import io.messager.core.domain.CallbackDelivery;
import io.messager.core.domain.CallbackDeliveryId;
import io.messager.core.domain.CallbackSubscription;
import io.messager.core.domain.CallbackSubscriptionId;
import io.messager.core.infrastructure.web.RequestMetadata;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

/**
 * Webhook management. Each delivery carries X-Request-Id, X-Webhook-Id (stable across retries), X-Webhook-Timestamp,
 * X-Webhook-Attempt and X-Signature = sha256=HMAC(secret, timestamp + "." + rawBody) for contractVersion 2
 * (contractVersion 1 keeps the legacy body-only signature). Any 2xx acknowledges; anything else is retried with
 * exponential backoff, then dead-lettered and eventually auto-paused.
 */
@RestController
@RequestMapping("/api/v1/callbacks")
public class CallbackController {
    private static final Set<String> SUBSCRIPTION_STATUSES = Set.of("ACTIVE", "PAUSED");
    private static final Set<String> DELIVERY_STATUSES = Set.of("PENDING", "CLAIMED", "RUNNING", "DONE", "FAILED", "RETRY", "DEAD");
    private final CallbackUseCase useCase;
    private final CallbackSubscriptionRepository subscriptions;
    private final CallbackDeliveryRepository deliveries;
    private final io.messager.core.infrastructure.callback.CallbackAccessStore accessStore;

    public CallbackController(CallbackUseCase useCase, CallbackSubscriptionRepository subscriptions, CallbackDeliveryRepository deliveries, io.messager.core.infrastructure.callback.CallbackAccessStore accessStore) {
        this.useCase = useCase; this.subscriptions = subscriptions; this.deliveries = deliveries; this.accessStore = accessStore;
    }

    // The secret is returned only here (and on rotate), once — afterwards it is only used to sign deliveries.
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Register callback", description = "Body: {\"url\":\"https://example.com/webhook\",\"description\":\"My agent\",\"integrationId\":null,\"contractVersion\":2}. contractVersion 1 (default, backward compatible) signs the body only; 2 signs timestamp.body and sends MESSAGE_RECEIVED events. The signing secret is returned once only.")
    @ApiResponses({
        @ApiResponse(responseCode = "201", description = "Callback registered with one-time signing secret", content = @Content(examples = @ExampleObject(value = "{\"id\":\"…\",\"url\":\"https://example.com/webhook\",\"secret\":\"whsec_…\",\"status\":\"ACTIVE\",\"contractVersion\":2}"))),
        @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content), @ApiResponse(responseCode = "403", description = "forbidden", content = @Content),
        @ApiResponse(responseCode = "404", description = "integration not found in this tenant", content = @Content),
        @ApiResponse(responseCode = "422", description = "invalid_callback_url or invalid_contract_version", content = @Content),
        @ApiResponse(responseCode = "429", description = "rate_limited", content = @Content)})
    public CallbackResponse register(@Valid @RequestBody RegisterCallbackRequest request, @AuthenticationPrincipal Jwt jwt) {
        CallbackSubscription created = useCase.register(TokenClaims.tenant(jwt), request.url(), request.description(), request.integrationId(), request.contractVersion(), TokenClaims.actor(jwt));
        return CallbackResponse.from(created, true, null);
    }

    @PutMapping("/{id}/cloudflare-access")
    @Operation(summary = "Set Cloudflare Access credentials for a callback", description = "Stores a Cloudflare Access service token (clientId/clientSecret), encrypted at rest, sent with every delivery of this callback. HTTPS destinations only; the secret is never returned.")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void setAccess(@PathVariable UUID id, @Valid @RequestBody AccessRequest request, @AuthenticationPrincipal Jwt jwt) {
        var subscription=useCase.require(TokenClaims.tenant(jwt), new CallbackSubscriptionId(id));
        try { accessStore.put(id, subscription.url(), request.clientId(), request.clientSecret()); }
        catch (IllegalArgumentException ex) { throw new ApiProblem(HttpStatus.UNPROCESSABLE_ENTITY, "invalid_access_credentials", "Cloudflare Access requires an HTTPS destination and valid credentials"); }
        catch (IllegalStateException ex) { throw new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "credential_key_unavailable", "Credential encryption is not configured"); }
    }

    @DeleteMapping("/{id}/cloudflare-access")
    @Operation(summary = "Remove Cloudflare Access credentials from a callback", description = "Deliveries of this callback stop sending the Cloudflare Access service token.")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteAccess(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        useCase.require(TokenClaims.tenant(jwt), new CallbackSubscriptionId(id));
        accessStore.remove(id);
    }

    public record AccessRequest(@NotBlank @Size(max=512) String clientId, @NotBlank @Size(max=512) String clientSecret) {
        @Override public String toString() { return "AccessRequest[redacted]"; }
    }

    @GetMapping
    @Operation(summary = "List callbacks", description = "Tenant-scoped, paginated (page, size<=100). Filters: status=ACTIVE|PAUSED, integrationId. Includes delivery counters; never the secret.")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "Callbacks"), @ApiResponse(responseCode = "400", description = "validation_error", content = @Content),
        @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content), @ApiResponse(responseCode = "403", description = "forbidden", content = @Content)})
    public ResponseEntity<List<CallbackResponse>> list(@AuthenticationPrincipal Jwt jwt, @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size,
                                                       @RequestParam(required = false) String status, @RequestParam(required = false) UUID integrationId) {
        Paging paging = Paging.simple(page, size);
        String filter = enumFilter(status, SUBSCRIPTION_STATUSES);
        var found = subscriptions.search(TokenClaims.tenant(jwt), filter, integrationId, paging.page(), paging.size());
        var stats = deliveries.stats(found.items().stream().map(s -> s.id().value()).toList());
        return paging.respond(found.items().stream().map(s -> CallbackResponse.from(s, false, stats.get(s.id().value()))).toList(), found.total());
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get callback")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "Callback"), @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content),
        @ApiResponse(responseCode = "403", description = "forbidden", content = @Content), @ApiResponse(responseCode = "404", description = "not_found", content = @Content)})
    public CallbackResponse get(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        CallbackSubscription subscription = useCase.require(TokenClaims.tenant(jwt), new CallbackSubscriptionId(id));
        return CallbackResponse.from(subscription, false, deliveries.stats(List.of(id)).get(id));
    }

    @PatchMapping("/{id}")
    @Operation(summary = "Update callback", description = "Change url, description or upgrade contractVersion from 1 to 2 (downgrades are refused).")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "Updated"), @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content),
        @ApiResponse(responseCode = "403", description = "forbidden", content = @Content), @ApiResponse(responseCode = "404", description = "not_found", content = @Content),
        @ApiResponse(responseCode = "422", description = "invalid_callback_url or invalid_contract_version", content = @Content)})
    public CallbackResponse update(@PathVariable UUID id, @Valid @RequestBody UpdateCallbackRequest request, @AuthenticationPrincipal Jwt jwt) {
        return CallbackResponse.from(useCase.update(TokenClaims.tenant(jwt), new CallbackSubscriptionId(id), request.url(), request.description(), request.contractVersion(), TokenClaims.actor(jwt)), false, null);
    }

    @PostMapping("/{id}/rotate-secret")
    @Operation(summary = "Rotate callback signing secret", description = "Returns the new secret once; deliveries queued afterwards are signed with it.")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "New secret, shown once"), @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content),
        @ApiResponse(responseCode = "403", description = "forbidden", content = @Content), @ApiResponse(responseCode = "404", description = "not_found", content = @Content),
        @ApiResponse(responseCode = "429", description = "rate_limited", content = @Content)})
    public CallbackResponse rotate(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return CallbackResponse.from(useCase.rotateSecret(TokenClaims.tenant(jwt), new CallbackSubscriptionId(id), TokenClaims.actor(jwt)), true, null);
    }

    @PostMapping("/{id}/test")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Send a test event", description = "Queues a WEBHOOK_TEST delivery (asynchronous — poll GET /{id}/deliveries). The webhook must be ACTIVE.")
    @ApiResponses({@ApiResponse(responseCode = "202", description = "Queued", content = @Content(examples = @ExampleObject(value = "{\"deliveryId\":\"…\"}"))),
        @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content), @ApiResponse(responseCode = "403", description = "forbidden", content = @Content),
        @ApiResponse(responseCode = "404", description = "not_found", content = @Content), @ApiResponse(responseCode = "409", description = "callback_paused", content = @Content),
        @ApiResponse(responseCode = "429", description = "rate_limited", content = @Content)})
    public TestResponse test(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        UUID deliveryId = useCase.test(TokenClaims.tenant(jwt), new CallbackSubscriptionId(id), TokenClaims.actor(jwt), RequestMetadata.requestId());
        return new TestResponse(deliveryId.toString());
    }

    @PostMapping("/{id}/retry")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Retry dead-lettered deliveries", description = "Requeues DEAD/FAILED deliveries of this callback with a fresh attempt budget; pass deliveryId to retry a single one. Does not resume a paused callback.")
    @ApiResponses({@ApiResponse(responseCode = "202", description = "Requeued count"), @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content),
        @ApiResponse(responseCode = "403", description = "forbidden", content = @Content), @ApiResponse(responseCode = "404", description = "not_found", content = @Content),
        @ApiResponse(responseCode = "429", description = "rate_limited", content = @Content)})
    public RetryResponse retry(@PathVariable UUID id, @RequestParam(required = false) UUID deliveryId, @AuthenticationPrincipal Jwt jwt) {
        return new RetryResponse(useCase.retry(TokenClaims.tenant(jwt), new CallbackSubscriptionId(id), deliveryId, TokenClaims.actor(jwt)));
    }

    @PostMapping("/{id}/pause")
    @Operation(summary = "Pause callback", description = "Queued events wait; nothing is delivered until resumed.")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "Paused"), @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content),
        @ApiResponse(responseCode = "403", description = "forbidden", content = @Content), @ApiResponse(responseCode = "404", description = "not_found", content = @Content)})
    public CallbackResponse pause(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return CallbackResponse.from(useCase.pause(TokenClaims.tenant(jwt), new CallbackSubscriptionId(id), TokenClaims.actor(jwt)), false, null);
    }

    @PostMapping("/{id}/resume")
    @Operation(summary = "Resume callback", description = "Also clears the consecutive-failure counter. Backlog is delivered in order.")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "Resumed"), @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content),
        @ApiResponse(responseCode = "403", description = "forbidden", content = @Content), @ApiResponse(responseCode = "404", description = "not_found", content = @Content)})
    public CallbackResponse resume(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return CallbackResponse.from(useCase.resume(TokenClaims.tenant(jwt), new CallbackSubscriptionId(id), TokenClaims.actor(jwt)), false, null);
    }

    @GetMapping("/{id}/deliveries")
    @Operation(summary = "Delivery history of a callback", description = "Newest first, paginated; filter by status (PENDING, RETRY, DONE, DEAD, FAILED...). Payloads are not returned.")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "Deliveries"), @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content),
        @ApiResponse(responseCode = "403", description = "forbidden", content = @Content), @ApiResponse(responseCode = "404", description = "not_found", content = @Content)})
    public ResponseEntity<List<DeliveryResponse>> deliveriesOf(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt, @RequestParam(required = false) Integer page,
                                                               @RequestParam(required = false) Integer size, @RequestParam(required = false) String status) {
        useCase.require(TokenClaims.tenant(jwt), new CallbackSubscriptionId(id));
        return searchDeliveries(jwt, new CallbackSubscriptionId(id), page, size, status);
    }

    @GetMapping("/deliveries")
    @Operation(summary = "Deliveries across all callbacks of the tenant", description = "Used for failure/retry monitoring: e.g. status=DEAD.")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "Deliveries"), @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content),
        @ApiResponse(responseCode = "403", description = "forbidden", content = @Content)})
    public ResponseEntity<List<DeliveryResponse>> allDeliveries(@AuthenticationPrincipal Jwt jwt, @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size,
                                                                @RequestParam(required = false) String status) {
        return searchDeliveries(jwt, null, page, size, status);
    }

    @GetMapping("/deliveries/{deliveryId}/attempts")
    @Operation(summary = "Attempt history of one delivery", description = "One row per HTTP attempt: outcome, status code, duration, sanitized error.")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "Attempts"), @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content),
        @ApiResponse(responseCode = "403", description = "forbidden", content = @Content), @ApiResponse(responseCode = "404", description = "not_found", content = @Content)})
    public List<AttemptResponse> attempts(@PathVariable UUID deliveryId, @AuthenticationPrincipal Jwt jwt) {
        var id = new CallbackDeliveryId(deliveryId);
        deliveries.findByIdForTenant(id, TokenClaims.tenant(jwt)).orElseThrow(() -> new NoSuchElementException("delivery not found"));
        return deliveries.attempts(id).stream().map(a -> new AttemptResponse(a.attemptNo(), a.startedAt(), a.durationMs(), a.outcome(), a.httpStatus(), a.error(), a.requestId())).toList();
    }

    private ResponseEntity<List<DeliveryResponse>> searchDeliveries(Jwt jwt, CallbackSubscriptionId subscriptionId, Integer page, Integer size, String status) {
        Paging paging = Paging.simple(page, size);
        var found = deliveries.search(TokenClaims.tenant(jwt), subscriptionId, enumFilter(status, DELIVERY_STATUSES), paging.page(), paging.size());
        return paging.respond(found.items().stream().map(DeliveryResponse::from).toList(), found.total());
    }

    private static String enumFilter(String value, Set<String> allowed) {
        if (value == null || value.isBlank()) return null;
        String upper = value.trim().toUpperCase();
        if (!allowed.contains(upper)) throw new ApiProblem(HttpStatus.BAD_REQUEST, "validation_error", "unknown status filter");
        return upper;
    }

    public record RegisterCallbackRequest(@NotBlank @Size(max = 500) String url, @Size(max = 200) String description, UUID integrationId, Integer contractVersion) { }
    public record UpdateCallbackRequest(@Size(max = 500) String url, @Size(max = 200) String description, Integer contractVersion) { }
    public record TestResponse(String deliveryId) { }
    public record RetryResponse(int requeued) { }
    public record AttemptResponse(int attempt, Instant startedAt, long durationMs, String outcome, Integer httpStatus, String error, String requestId) { }

    public record DeliveryResponse(String id, String callbackId, String eventId, String eventType, String status, int attempt, int maxAttempts, Integer lastStatusCode,
                                   String lastError, Instant createdAt, Instant nextAttemptAt, Instant deliveredAt, Instant deadAt) {
        static DeliveryResponse from(CallbackDelivery d) {
            boolean waiting = d.status().name().equals("PENDING") || d.status().name().equals("RETRY");
            return new DeliveryResponse(d.id().value().toString(), d.callbackSubscriptionId().value().toString(), d.eventId() == null ? null : d.eventId().toString(), d.eventType(),
                d.status().name(), d.attempt(), d.maxAttempts(), d.lastStatusCode(), d.lastError(), d.createdAt(), waiting ? d.availableAt() : null, d.deliveredAt(), d.deadAt());
        }
    }

    /** {@code secret} is populated only in create/rotate responses. */
    public record CallbackResponse(String id, String url, String secret, String description, String status, int contractVersion, String integrationId,
                                   int consecutiveFailures, String pausedReason, Instant pausedAt, Instant createdAt, Instant updatedAt,
                                   Long pendingDeliveries, Long deadDeliveries, Long deliveredCount, Instant lastDeliveredAt, Instant lastFailureAt) {
        static CallbackResponse from(CallbackSubscription s, boolean withSecret, CallbackDeliveryRepository.Stats stats) {
            return new CallbackResponse(s.id().value().toString(), s.url(), withSecret ? s.secret() : null, s.description(), s.status().name(), s.contractVersion(),
                s.integrationId() == null ? null : s.integrationId().toString(), s.consecutiveFailures(), s.pausedReason(), s.pausedAt(), s.createdAt(), s.updatedAt(),
                stats == null ? null : stats.pending(), stats == null ? null : stats.dead(), stats == null ? null : stats.done(),
                stats == null ? null : stats.lastDeliveredAt(), stats == null ? null : stats.lastFailureAt());
        }
    }
}
