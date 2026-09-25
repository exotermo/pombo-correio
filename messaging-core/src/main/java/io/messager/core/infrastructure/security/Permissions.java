package io.messager.core.infrastructure.security;

import java.util.List;
import java.util.Set;
import org.springframework.security.oauth2.jwt.Jwt;

/** Single place that answers "may this token do X?" for the three token kinds the API issues. */
public final class Permissions {
    public static final Set<String> ALL = Set.of(
        "channels:read", "channels:manage", "messages:read", "messages:send", "contacts:read", "contacts:manage",
        "groups:read", "groups:manage", "callbacks:read", "callbacks:manage", "integrations:read",
        "integrations:manage", "audit:read", "printers:read", "printers:manage", "users:manage", "billing:read", "system:read");

    private Permissions() { }

    public static boolean isDashboard(Jwt jwt) { return "dashboard".equals(jwt.getClaimAsString("token_use")); }
    public static boolean isIntegration(Jwt jwt) { return "integration".equals(jwt.getClaimAsString("token_use")); }

    public static boolean allowed(Jwt jwt, String permission) {
        if (isDashboard(jwt)) return DashboardRole.parse(jwt.getClaimAsString("role")).map(r -> r.has(permission)).orElse(false);
        List<String> scopes = jwt.getClaimAsStringList("scope");
        Set<String> granted = scopes == null ? Set.of() : Set.copyOf(scopes);
        if (granted.contains(permission)) return true;
        String resource = permission.substring(0, permission.indexOf(':'));
        // X:manage implies X:read; the legacy channels:manage grant also covered contacts and groups writes.
        if (permission.endsWith(":read") && granted.contains(resource + ":manage")) return true;
        if (("contacts:manage".equals(permission) || "groups:manage".equals(permission)
            || "contacts:read".equals(permission) || "groups:read".equals(permission)) && granted.contains("channels:manage")) return true;
        // Tenant-wide technical (client_credentials) tokens have always been able to read; integration tokens must hold the scope.
        return !isIntegration(jwt) && permission.endsWith(":read") && !"billing:read".equals(permission);
    }
}
