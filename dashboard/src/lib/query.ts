export type QueryValue = string | number | boolean | null | undefined;

/** Builds "?a=1&b=x" skipping empty values; keys and values are encoded. Returns "" when nothing remains. */
export function buildQuery(params: Record<string, QueryValue>): string {
  const parts: string[] = [];
  for (const [key, value] of Object.entries(params)) {
    if (value === null || value === undefined) continue;
    const text = String(value).trim();
    if (text === "") continue;
    parts.push(`${encodeURIComponent(key)}=${encodeURIComponent(text)}`);
  }
  return parts.length ? `?${parts.join("&")}` : "";
}

export function pageCount(total: number, size: number): number {
  return size <= 0 ? 0 : Math.max(1, Math.ceil(total / size));
}

/** yyyy-mm-dd (a date input, local time) to the ISO instant at 00:00 local; `endOfDay` returns the start of the next day. */
export function localDateToIso(date: string, endOfDay = false): string | undefined {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(date)) return undefined;
  const [y, m, d] = date.split("-").map(Number);
  const value = new Date(y, m - 1, d + (endOfDay ? 1 : 0));
  return Number.isNaN(value.getTime()) ? undefined : value.toISOString();
}

export interface AuditFilters {
  from: string; to: string; action: string; actor: string; integrationId: string;
  resourceType: string; resourceId: string; result: string; requestId: string; q: string;
}

export const EMPTY_AUDIT_FILTERS: AuditFilters = { from: "", to: "", action: "", actor: "", integrationId: "", resourceType: "", resourceId: "", result: "", requestId: "", q: "" };

/** Maps the form state to the API's query parameters (period dates become inclusive ISO instants). */
export function auditQuery(filters: AuditFilters): Record<string, QueryValue> {
  return {
    from: localDateToIso(filters.from), to: localDateToIso(filters.to, true), action: filters.action, actor: filters.actor,
    integrationId: filters.integrationId, resourceType: filters.resourceType, resourceId: filters.resourceId,
    result: filters.result, requestId: filters.requestId, q: filters.q,
  };
}
