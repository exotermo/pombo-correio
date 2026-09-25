package io.messager.core.infrastructure.security;

import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

/**
 * Human dashboard roles and the permissions they carry. The server is the only authority: the
 * SPA hides buttons for convenience but every route is enforced in {@link SecurityConfiguration}.
 * BILLING is reserved for the future billing surface and carries no operational permission yet.
 */
public enum DashboardRole {
    OWNER(Permissions.ALL),
    ADMIN(Permissions.ALL),
    OPERATOR(Set.of("channels:read", "contacts:read", "groups:read", "callbacks:read", "printers:read",
        "integrations:read", "messages:read", "messages:send", "contacts:manage", "groups:manage", "system:read")),
    VIEWER(Set.of("channels:read", "contacts:read", "groups:read", "callbacks:read", "printers:read",
        "integrations:read", "messages:read", "audit:read", "system:read")),
    BILLING(Set.of("billing:read"));

    private final Set<String> permissions;

    DashboardRole(Set<String> permissions) { this.permissions = permissions; }

    public boolean has(String permission) { return this == OWNER || this == ADMIN ? Permissions.ALL.contains(permission) : permissions.contains(permission); }
    public Set<String> permissions() { return permissions; }

    public static Optional<DashboardRole> parse(String value) {
        if (value == null) return Optional.empty();
        try { return Optional.of(valueOf(value)); } catch (IllegalArgumentException e) { return Optional.empty(); }
    }

    public static Set<String> names() {
        var names = EnumSet.allOf(DashboardRole.class);
        return names.stream().map(Enum::name).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }
}
