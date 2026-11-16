package io.messager.core.api;

import io.messager.core.application.IntegrationRepository;
import io.messager.core.application.IntegrationUseCase;
import io.messager.core.domain.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/integrations")
public class IntegrationController {
    private static final Map<String, String> SORTABLE = Map.of("createdAt", "i.created_at", "name", "i.name", "lastSeenAt", "i.last_seen_at", "status", "i.status");
    private final IntegrationUseCase useCase;
    private final IntegrationRepository integrations;

    private io.messager.core.application.OfflineReplyRepository offlineReplies;

    public IntegrationController(IntegrationUseCase useCase, IntegrationRepository integrations) { this.useCase = useCase; this.integrations = integrations; }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setOfflineReplies(io.messager.core.application.OfflineReplyRepository offlineReplies) { this.offlineReplies = offlineReplies; }

    /** Texts the core sends to the person when this integration's callback cannot be delivered (empty = off). */
    @GetMapping("/{id}/offline-replies")
    @Operation(summary = "Get the 'consumer is down' replies", description = "Human OWNER/ADMIN only. offline = sent on the first failed delivery of an inbound message (at most once per contact every 10 min); dead = sent when the delivery is given up. Null = off.")
    public OfflineReplies offlineReplies(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        load(id, jwt);
        var t = offlineReplies.find(id).orElse(new io.messager.core.application.OfflineReplyRepository.Texts(null, null));
        return new OfflineReplies(t.offline(), t.dead());
    }

    @PutMapping("/{id}/offline-replies")
    @Operation(summary = "Set the 'consumer is down' replies", description = "Human OWNER/ADMIN only. Body: {\"offline\":\"...\",\"dead\":\"...\"}; blank or null turns one off. Up to 500 characters each.")
    public OfflineReplies setOfflineReplies(@PathVariable UUID id, @Valid @RequestBody OfflineReplies body, @AuthenticationPrincipal Jwt jwt) {
        load(id, jwt);
        String offline = blankToNull(body.offline());
        String dead = blankToNull(body.dead());
        offlineReplies.save(id, offline, dead);
        integrations.appendEvent(id, "INTEGRATION_OFFLINE_REPLIES_SET", "SUCCESS", "offline=" + (offline != null) + " dead=" + (dead != null));
        return new OfflineReplies(offline, dead);
    }

    public record OfflineReplies(@Size(max = 500) String offline, @Size(max = 500) String dead) { }

    private static String blankToNull(String s) { return s == null || s.isBlank() ? null : s.strip(); }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Create an external integration",
        description = "Human OWNER/ADMIN only. Creates a tenant-scoped integration and returns its client secret exactly once. Set preset=AI_AGENT to get the generic AI-agent scope set (messages:read/send/receive, callbacks:receive, tasks:create/execute).")
    @ApiResponses({
        @ApiResponse(responseCode = "201", description = "Created; clientSecret is shown only here", content = @Content(examples = @ExampleObject(value = "{\"integration\":{\"id\":\"6f1c…\",\"slug\":\"meu-agente\",\"status\":\"ACTIVE\",\"scopes\":[\"messages:send\"]},\"clientId\":\"meu-agente-a1b2c3d4\",\"clientSecret\":\"<shown once>\"}"))),
        @ApiResponse(responseCode = "400", description = "validation_error", content = @Content),
        @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content),
        @ApiResponse(responseCode = "403", description = "forbidden", content = @Content),
        @ApiResponse(responseCode = "409", description = "integration_slug_conflict", content = @Content),
        @ApiResponse(responseCode = "422", description = "invalid_slug or invalid_scope", content = @Content),
        @ApiResponse(responseCode = "429", description = "rate_limited", content = @Content)})
    public CreatedResponse create(@Valid @RequestBody CreateRequest request, @AuthenticationPrincipal Jwt jwt) {
        var created = useCase.create(TokenClaims.tenant(jwt), request.slug(), request.name(), request.description(), request.integrationType(), request.iconKey(),
            request.homepageUrl(), request.webhookUrl(), request.requestedScopes(), "AI_AGENT".equalsIgnoreCase(request.preset()), TokenClaims.actor(jwt));
        return new CreatedResponse(view(created.integration()), created.integration().clientId(), created.clientSecret());
    }

    @GetMapping
    @Operation(summary = "List integrations", description = "Tenant-scoped, paginated (page, size<=100, sort=createdAt|name|lastSeenAt|status,asc|desc). Totals in X-Total-Count.")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "Integrations of the token's tenant"),
        @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content), @ApiResponse(responseCode = "403", description = "forbidden", content = @Content)})
    public ResponseEntity<List<View>> list(@AuthenticationPrincipal Jwt jwt,
                                           @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size,
                                           @RequestParam(required = false) String sort, @RequestParam(required = false) String status,
                                           @RequestParam(required = false, name = "q") String text) {
        Paging paging = Paging.of(page, size, sort, SORTABLE, "createdAt", false);
        String statusFilter = status == null || status.isBlank() ? null : parseStatus(status);
        var result = integrations.search(TokenClaims.tenant(jwt), statusFilter, text == null || text.isBlank() ? null : text.trim(), paging.column(), paging.ascending(), paging.page(), paging.size());
        var stats = integrations.stats(result.items().stream().map(Integration::id).toList());
        return paging.respond(result.items().stream().map(i -> View.from(i, stats.get(i.id()))).toList(), result.total());
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get an integration")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "Integration (never includes a secret)"), @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content),
        @ApiResponse(responseCode = "403", description = "forbidden", content = @Content), @ApiResponse(responseCode = "404", description = "not_found (also for other tenants' ids)", content = @Content)})
    public View get(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) { return view(load(id, jwt)); }

    @GetMapping("/me")
    @Operation(summary = "Who am I", description = "Integration tokens only. Returns the integration that owns the presented token.")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "Calling integration"), @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content),
        @ApiResponse(responseCode = "403", description = "forbidden (not an integration token)", content = @Content), @ApiResponse(responseCode = "404", description = "not_found", content = @Content)})
    public View me(@AuthenticationPrincipal Jwt jwt) {
        UUID integrationId = TokenClaims.integrationId(jwt).orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN));
        return view(load(integrationId, jwt));
    }

    @PatchMapping("/{id}")
    @Operation(summary = "Update an integration", description = "Human OWNER/ADMIN only. Body fields are optional; requestedScopes replaces the scope set (validated against the allowlist). Emits INTEGRATION_UPDATED and, when scopes change, INTEGRATION_SCOPE_CHANGED.")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "Updated"), @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content),
        @ApiResponse(responseCode = "403", description = "forbidden", content = @Content), @ApiResponse(responseCode = "404", description = "not_found", content = @Content),
        @ApiResponse(responseCode = "409", description = "integration_revoked", content = @Content), @ApiResponse(responseCode = "422", description = "invalid_scope", content = @Content)})
    public View update(@PathVariable UUID id, @Valid @RequestBody UpdateRequest request, @AuthenticationPrincipal Jwt jwt) {
        return view(useCase.update(TokenClaims.tenant(jwt), id, request.name(), request.description(), request.homepageUrl(), request.webhookUrl(), request.requestedScopes(), TokenClaims.actor(jwt)));
    }

    @PostMapping("/{id}/disable")
    @Operation(summary = "Disable an integration", description = "Reversible. A disabled integration cannot obtain tokens; tokens already issued expire within 15 minutes.")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "Disabled"), @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content),
        @ApiResponse(responseCode = "403", description = "forbidden", content = @Content), @ApiResponse(responseCode = "404", description = "not_found", content = @Content)})
    public View disable(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) { return view(useCase.setStatus(TokenClaims.tenant(jwt), id, false, TokenClaims.actor(jwt))); }

    @PostMapping("/{id}/enable")
    @Operation(summary = "Enable an integration")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "Enabled"), @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content),
        @ApiResponse(responseCode = "403", description = "forbidden", content = @Content), @ApiResponse(responseCode = "404", description = "not_found", content = @Content),
        @ApiResponse(responseCode = "409", description = "integration_revoked", content = @Content)})
    public View enable(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) { return view(useCase.setStatus(TokenClaims.tenant(jwt), id, true, TokenClaims.actor(jwt))); }

    @PostMapping("/{id}/revoke")
    @Operation(summary = "Revoke an integration permanently", description = "Irreversible: destroys the credential and blocks future tokens. Use disable for a reversible stop.")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "Revoked"), @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content),
        @ApiResponse(responseCode = "403", description = "forbidden", content = @Content), @ApiResponse(responseCode = "404", description = "not_found", content = @Content)})
    public View revoke(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) { return view(useCase.revoke(TokenClaims.tenant(jwt), id, TokenClaims.actor(jwt))); }

    @PostMapping("/{id}/rotate-secret")
    @Operation(summary = "Rotate the client secret", description = "Returns the new secret exactly once; the previous secret stops working immediately (tokens already issued live up to 15 minutes).")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "New secret, shown once"), @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content),
        @ApiResponse(responseCode = "403", description = "forbidden", content = @Content), @ApiResponse(responseCode = "404", description = "not_found", content = @Content),
        @ApiResponse(responseCode = "409", description = "integration_revoked", content = @Content), @ApiResponse(responseCode = "429", description = "rate_limited", content = @Content)})
    public CreatedResponse rotate(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        var created = useCase.rotateSecret(TokenClaims.tenant(jwt), id, TokenClaims.actor(jwt));
        return new CreatedResponse(view(created.integration()), created.integration().clientId(), created.clientSecret());
    }

    @PostMapping("/heartbeat")
    @Operation(summary = "Integration heartbeat", description = "Integration tokens only. Updates lastSeenAt and records a HEARTBEAT event.")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "Calling integration, refreshed"), @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content),
        @ApiResponse(responseCode = "403", description = "forbidden (not an integration token)", content = @Content), @ApiResponse(responseCode = "409", description = "integration_not_active", content = @Content),
        @ApiResponse(responseCode = "429", description = "rate_limited", content = @Content)})
    public View heartbeat(@AuthenticationPrincipal Jwt jwt) {
        UUID integrationId = TokenClaims.integrationId(jwt).orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN));
        return view(useCase.heartbeat(TokenClaims.tenant(jwt), integrationId));
    }

    @GetMapping("/{id}/events")
    @Operation(summary = "Integration event log", description = "Newest first, paginated. Includes token issuance, secret rotation, status changes and heartbeats; never secrets.")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "Events"), @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content),
        @ApiResponse(responseCode = "403", description = "forbidden", content = @Content), @ApiResponse(responseCode = "404", description = "not_found", content = @Content)})
    public ResponseEntity<List<IntegrationRepository.Event>> events(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt,
                                                                    @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        load(id, jwt);
        Paging paging = Paging.simple(page, size);
        var result = integrations.events(id, TokenClaims.tenant(jwt), paging.page(), paging.size());
        return paging.respond(result.items(), result.total());
    }

    private Integration load(UUID id, Jwt jwt) {
        return integrations.findByIdForTenant(id, TokenClaims.tenant(jwt)).orElseThrow(() -> new NoSuchElementException("integration not found"));
    }

    private View view(Integration integration) { return View.from(integration, integrations.stats(List.of(integration.id())).get(integration.id())); }

    private static String parseStatus(String value) {
        try { return IntegrationStatus.valueOf(value.toUpperCase()).name(); }
        catch (IllegalArgumentException e) { throw new io.messager.core.application.ApiProblem(HttpStatus.BAD_REQUEST, "validation_error", "unknown status filter"); }
    }

    public record CreateRequest(@NotBlank @Size(max = 100) String slug, @NotBlank @Size(max = 200) String name, @Size(max = 2000) String description,
                                @NotNull IntegrationType integrationType, @Size(max = 100) String iconKey, @Size(max = 500) String homepageUrl,
                                @Size(max = 500) String webhookUrl, Set<String> requestedScopes, @Size(max = 32) String preset) { }
    public record UpdateRequest(@Size(min = 1, max = 200) String name, @Size(max = 2000) String description, @Size(max = 500) String homepageUrl,
                                @Size(max = 500) String webhookUrl, Set<String> requestedScopes) { }
    public record CreatedResponse(View integration, String clientId, String clientSecret) { }
    public record View(String id, String slug, String name, String description, String integrationType, String iconKey, String homepageUrl,
                       String webhookUrl, String status, String clientId, Set<String> scopes, Instant createdAt, Instant updatedAt,
                       Instant lastSeenAt, Instant disabledAt, long eventCount, long failureCount, Instant lastEventAt) {
        static View from(Integration i, IntegrationRepository.Stats stats) {
            return new View(i.id().toString(), i.slug(), i.name(), i.description(), i.integrationType().name(), i.iconKey(), i.homepageUrl(),
                i.webhookUrl(), i.status().name(), i.clientId(), i.scopes().stream().sorted().collect(Collectors.toCollection(LinkedHashSet::new)),
                i.createdAt(), i.updatedAt(), i.lastSeenAt(), i.disabledAt(), stats == null ? 0 : stats.events(), stats == null ? 0 : stats.failures(),
                stats == null ? null : stats.lastEventAt());
        }
    }
}
