import { DASHBOARD_ROLES, type DashboardRole } from "../lib/permissions.ts";

export type { DashboardRole } from "../lib/permissions.ts";

/**
 * Display hint only. The core validates the JWT and enforces every read and write; this just decides what to show.
 * Unknown or malformed roles map to null, which the UI treats as having no permissions.
 */
export function dashboardRoleFromToken(token: string): DashboardRole | null {
  try {
    const payload = token.split(".")[1];
    if (!payload) return null;
    const decoded = atob(payload.replace(/-/g, "+").replace(/_/g, "/"));
    const role = (JSON.parse(decoded) as { role?: unknown }).role;
    return (DASHBOARD_ROLES as readonly unknown[]).includes(role) ? (role as DashboardRole) : null;
  } catch { return null; }
}

/** The user id (JWT subject) of a dashboard token, used to avoid offering self-service actions on your own account. */
export function dashboardUserIdFromToken(token: string): string | null {
  try {
    const payload = token.split(".")[1];
    if (!payload) return null;
    const sub = (JSON.parse(atob(payload.replace(/-/g, "+").replace(/_/g, "/"))) as { sub?: unknown }).sub;
    return typeof sub === "string" ? sub : null;
  } catch { return null; }
}
