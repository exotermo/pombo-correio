// Mirror of messaging-core's DashboardRole/Permissions matrix, used ONLY to hide controls a user cannot use.
// The server remains the sole authority: every route is enforced there and answers 403 regardless of what this says.

export const DASHBOARD_ROLES = ["OWNER", "ADMIN", "OPERATOR", "VIEWER", "BILLING"] as const;
export type DashboardRole = (typeof DASHBOARD_ROLES)[number];

export type Permission =
  | "channels:read" | "channels:manage" | "messages:read" | "messages:send" | "contacts:read" | "contacts:manage"
  | "groups:read" | "groups:manage" | "callbacks:read" | "callbacks:manage" | "integrations:read" | "integrations:manage"
  | "audit:read" | "printers:read" | "printers:manage" | "users:manage" | "billing:read" | "system:read";

const ALL: readonly Permission[] = [
  "channels:read", "channels:manage", "messages:read", "messages:send", "contacts:read", "contacts:manage",
  "groups:read", "groups:manage", "callbacks:read", "callbacks:manage", "integrations:read", "integrations:manage",
  "audit:read", "printers:read", "printers:manage", "users:manage", "billing:read", "system:read",
];

const OPERATOR: readonly Permission[] = ["channels:read", "contacts:read", "groups:read", "callbacks:read", "printers:read", "integrations:read",
  "messages:read", "messages:send", "contacts:manage", "groups:manage", "system:read"];
const VIEWER: readonly Permission[] = ["channels:read", "contacts:read", "groups:read", "callbacks:read", "printers:read", "integrations:read",
  "messages:read", "audit:read", "system:read"];

const MATRIX: Record<DashboardRole, ReadonlySet<Permission>> = {
  OWNER: new Set(ALL),
  ADMIN: new Set(ALL),
  OPERATOR: new Set(OPERATOR),
  VIEWER: new Set(VIEWER),
  BILLING: new Set<Permission>(["billing:read"]),
};

export function can(role: DashboardRole | null, permission: Permission): boolean {
  return role !== null && MATRIX[role].has(permission);
}

const ADMIN_MANAGEABLE: readonly DashboardRole[] = ["OPERATOR", "VIEWER", "BILLING"];

/** Roles the actor may grant when inviting or changing roles: OWNER anything, ADMIN only the operational roles. */
export function assignableRoles(actor: DashboardRole | null): readonly DashboardRole[] {
  if (actor === "OWNER") return DASHBOARD_ROLES;
  if (actor === "ADMIN") return ADMIN_MANAGEABLE;
  return [];
}

/** Whether the actor may change/disable/remove a user currently holding `target`. */
export function canManageUser(actor: DashboardRole | null, target: DashboardRole): boolean {
  if (actor === "OWNER") return true;
  return actor === "ADMIN" && ADMIN_MANAGEABLE.includes(target);
}

export const ROLE_LABELS: Record<DashboardRole, string> = {
  OWNER: "Proprietário", ADMIN: "Administrador", OPERATOR: "Operador", VIEWER: "Leitura", BILLING: "Financeiro",
};
