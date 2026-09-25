package io.messager.core.api;

import io.messager.core.application.ApiProblem;
import io.messager.core.infrastructure.security.DashboardRole;
import io.messager.core.infrastructure.security.DashboardSessions;
import io.messager.core.infrastructure.security.DashboardUserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

/** Human user administration for the dashboard. Requires a human OWNER/ADMIN token (users:manage). */
@RestController
@RequestMapping("/api/v1/dashboard-users")
public class DashboardUserController {
    private static final Map<String, String> SORTABLE = Map.of("createdAt", "created_at", "email", "email", "role", "role", "lastLoginAt", "last_login_at", "status", "status");
    private final DashboardUserService users;
    private final DashboardSessions sessions;

    public DashboardUserController(DashboardUserService users, DashboardSessions sessions) { this.users = users; this.sessions = sessions; }

    @GetMapping
    @Operation(summary = "List dashboard users", description = "Tenant-scoped, paginated (page, size<=100, sort=createdAt|email|role|lastLoginAt|status,asc|desc). Filters: role, status, q (email).")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "Users"), @ApiResponse(responseCode = "400", description = "validation_error", content = @Content),
        @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content), @ApiResponse(responseCode = "403", description = "forbidden", content = @Content)})
    public ResponseEntity<List<DashboardUserService.UserView>> list(@AuthenticationPrincipal Jwt jwt, @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size,
                                                                     @RequestParam(required = false) String sort, @RequestParam(required = false) String role,
                                                                     @RequestParam(required = false) String status, @RequestParam(required = false, name = "q") String text) {
        Paging paging = Paging.of(page, size, sort, SORTABLE, "createdAt", false);
        String roleFilter = role == null || role.isBlank() ? null : DashboardRole.parse(role.toUpperCase()).orElseThrow(() -> new ApiProblem(HttpStatus.BAD_REQUEST, "validation_error", "unknown role")).name();
        String statusFilter = status == null || status.isBlank() ? null : status.toUpperCase();
        if (statusFilter != null && !List.of("INVITED", "ACTIVE", "DISABLED").contains(statusFilter)) throw new ApiProblem(HttpStatus.BAD_REQUEST, "validation_error", "unknown status");
        var found = users.list(TokenClaims.tenantUuid(jwt), roleFilter, statusFilter, text == null || text.isBlank() ? null : text.trim(), paging.column(), paging.ascending(), paging.page(), paging.size());
        return paging.respond(found.items(), found.total());
    }

    @PostMapping("/invite")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Invite a dashboard user", description = "Body: {\"email\":\"ana@example.com\",\"role\":\"OPERATOR\"}. The single-use activation link is emailed, never returned. OWNER may grant any role; ADMIN may grant OPERATOR, VIEWER and BILLING.")
    @ApiResponses({@ApiResponse(responseCode = "202", description = "Invitation sent"), @ApiResponse(responseCode = "400", description = "validation_error", content = @Content),
        @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content), @ApiResponse(responseCode = "403", description = "forbidden", content = @Content),
        @ApiResponse(responseCode = "409", description = "dashboard_user_exists", content = @Content), @ApiResponse(responseCode = "429", description = "rate_limited", content = @Content),
        @ApiResponse(responseCode = "503", description = "dashboard_auth_unavailable (SMTP not configured)", content = @Content)})
    public void invite(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody InviteRequest request) { users.invite(actor(jwt), request.email(), request.role()); }

    @PatchMapping("/{id}/role")
    @Operation(summary = "Change a user's role", description = "Revokes the user's sessions so the new role applies immediately. You cannot change yourself, and the last OWNER cannot be demoted.")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "Updated user"), @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content),
        @ApiResponse(responseCode = "403", description = "forbidden", content = @Content), @ApiResponse(responseCode = "404", description = "not_found", content = @Content),
        @ApiResponse(responseCode = "409", description = "cannot_modify_self or last_owner", content = @Content)})
    public DashboardUserService.UserView role(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @Valid @RequestBody RoleRequest request) { return users.changeRole(actor(jwt), id, request.role()); }

    @PostMapping("/{id}/disable")
    @Operation(summary = "Disable a user", description = "The user can no longer sign in and every session is revoked.")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "Disabled"), @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content),
        @ApiResponse(responseCode = "403", description = "forbidden", content = @Content), @ApiResponse(responseCode = "404", description = "not_found", content = @Content),
        @ApiResponse(responseCode = "409", description = "cannot_modify_self, last_owner or already disabled", content = @Content)})
    public DashboardUserService.UserView disable(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) { return users.setEnabled(actor(jwt), id, false); }

    @PostMapping("/{id}/enable")
    @Operation(summary = "Enable a disabled user")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "Enabled"), @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content),
        @ApiResponse(responseCode = "403", description = "forbidden", content = @Content), @ApiResponse(responseCode = "404", description = "not_found", content = @Content),
        @ApiResponse(responseCode = "409", description = "user is not disabled", content = @Content)})
    public DashboardUserService.UserView enable(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) { return users.setEnabled(actor(jwt), id, true); }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Remove a user", description = "Permanent. Audit history keeps the user id as actor. The last OWNER and yourself cannot be removed.")
    @ApiResponses({@ApiResponse(responseCode = "204", description = "Removed"), @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content),
        @ApiResponse(responseCode = "403", description = "forbidden", content = @Content), @ApiResponse(responseCode = "404", description = "not_found", content = @Content),
        @ApiResponse(responseCode = "409", description = "cannot_modify_self or last_owner", content = @Content)})
    public void delete(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) { users.delete(actor(jwt), id); }

    @GetMapping("/sessions")
    @Operation(summary = "List dashboard sessions", description = "Active sessions of the tenant (includeInactive=true adds revoked/expired). Filter: userId. Paginated.")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "Sessions"), @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content),
        @ApiResponse(responseCode = "403", description = "forbidden", content = @Content)})
    public ResponseEntity<List<SessionView>> sessions(@AuthenticationPrincipal Jwt jwt, @RequestParam(required = false) UUID userId, @RequestParam(defaultValue = "false") boolean includeInactive,
                                                      @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        Paging paging = Paging.simple(page, size);
        String current = jwt.getClaimAsString("sid");
        var found = sessions.list(TokenClaims.tenantUuid(jwt), userId, includeInactive, paging.page(), paging.size());
        return paging.respond(found.items().stream().map(s -> SessionView.from(s, current)).toList(), found.total());
    }

    @PostMapping("/sessions/revoke-all")
    @Operation(summary = "Revoke sessions", description = "Body (optional): {\"userId\":\"…\",\"keepCurrent\":true}. Without userId every session of the tenant is revoked; keepCurrent (default true) spares the caller's own session.")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "Number of sessions revoked"), @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content),
        @ApiResponse(responseCode = "403", description = "forbidden", content = @Content), @ApiResponse(responseCode = "404", description = "user not found in this tenant", content = @Content)})
    public RevokeResponse revokeAll(@AuthenticationPrincipal Jwt jwt, @RequestBody(required = false) RevokeRequest request) {
        RevokeRequest body = request == null ? new RevokeRequest(null, null) : request;
        return new RevokeResponse(users.revokeSessions(actor(jwt), body.userId(), body.keepCurrent() == null || body.keepCurrent()));
    }

    @DeleteMapping("/sessions/{sessionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Revoke one session")
    @ApiResponses({@ApiResponse(responseCode = "204", description = "Revoked"), @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content),
        @ApiResponse(responseCode = "403", description = "forbidden", content = @Content), @ApiResponse(responseCode = "404", description = "not_found", content = @Content)})
    public void revokeOne(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID sessionId) { users.revokeSession(actor(jwt), sessionId); }

    private static DashboardUserService.Actor actor(Jwt jwt) {
        String sid = jwt.getClaimAsString("sid");
        return new DashboardUserService.Actor(UUID.fromString(jwt.getSubject()), TokenClaims.tenantUuid(jwt),
            DashboardRole.parse(jwt.getClaimAsString("role")).orElseThrow(() -> new ApiProblem(HttpStatus.FORBIDDEN, "forbidden", "operation is not allowed")), sid == null ? null : UUID.fromString(sid));
    }

    public record InviteRequest(@NotBlank @Email String email, @NotBlank String role) { }
    public record RoleRequest(@NotBlank String role) { }
    public record RevokeRequest(UUID userId, Boolean keepCurrent) { }
    public record RevokeResponse(int revoked) { }
    public record SessionView(String id, String userId, String email, Instant createdAt, Instant lastSeenAt, Instant expiresAt, Instant revokedAt, String ip, String userAgent, boolean current) {
        static SessionView from(DashboardSessions.View v, String currentSid) {
            return new SessionView(v.id().toString(), v.userId().toString(), v.email(), v.createdAt(), v.lastSeenAt(), v.expiresAt(), v.revokedAt(), v.ip(), v.userAgent(), v.id().toString().equals(currentSid));
        }
    }
}
