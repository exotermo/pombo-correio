package io.messager.core.api;

import io.messager.core.application.RegisterTenantUseCase;
import io.messager.core.infrastructure.security.AdminProperties;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;

@RestController
@RequestMapping("/api/v1/admin")
@EnableConfigurationProperties(AdminProperties.class)
public class AdminController {
    private final RegisterTenantUseCase registerTenant;
    private final AdminProperties adminProperties;

    public AdminController(RegisterTenantUseCase registerTenant, AdminProperties adminProperties) {
        this.registerTenant = registerTenant;
        this.adminProperties = adminProperties;
    }

    @PostMapping("/tenants")
    @Operation(summary = "Create tenant", description = "Bootstrap endpoint protected by X-Admin-Token. clientSecret is returned only once.")
    @ApiResponse(responseCode = "200", description = "Tenant and client credentials created")
    @ApiResponse(responseCode = "401", description = "Invalid admin token", content = @io.swagger.v3.oas.annotations.media.Content)
    public TenantCreatedResponse createTenant(@RequestBody CreateTenantRequest request,
                                               @RequestHeader("X-Admin-Token") String adminToken) {
        if (adminProperties.token() == null || adminProperties.token().isBlank() || !adminProperties.token().equals(adminToken)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "invalid admin token");
        }
        var result = registerTenant.register(request.name());
        return new TenantCreatedResponse(result.tenant().id().value().toString(), result.tenant().clientId(), result.clientSecret());
    }

    public record CreateTenantRequest(@NotBlank String name) { }

    // clientSecret is returned only in this response — it is never retrievable again.
    public record TenantCreatedResponse(String tenantId, String clientId, String clientSecret) { }
}
