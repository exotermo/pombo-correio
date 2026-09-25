package io.messager.core.api;

import io.messager.core.infrastructure.security.AdminProperties;
import io.messager.core.infrastructure.security.DashboardAuthService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/admin/dashboard-invitations")
public class DashboardBootstrapController {
    private final DashboardAuthService auth;
    private final AdminProperties admin;
    public DashboardBootstrapController(DashboardAuthService auth,AdminProperties admin) { this.auth=auth; this.admin=admin; }
    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary="Bootstrap first dashboard admin",description="Operator-only X-Admin-Token. Body: {tenantId,email}. Sends activation link; never returns a password or link.")
    public void invite(@RequestHeader(value="X-Admin-Token",required=false) String token,@Valid @RequestBody BootstrapRequest request) {
        if(token==null || admin.token()==null || admin.token().isBlank() ||
            !MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8),admin.token().getBytes(StandardCharsets.UTF_8)))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        auth.invite(request.tenantId(),request.email(),auth.hasUsers(request.tenantId()) ? "ADMIN" : "OWNER","admin-token");
    }
    public record BootstrapRequest(@NotNull UUID tenantId,@NotBlank @Email String email) { }
}
