// Masks sensitive values shown in the UI. The server already refuses to store secrets in audit text; this is a second,
// display-level layer for personal data (emails, phone numbers, addresses) and anything that still looks like a credential.

const EMAIL = /([A-Za-z0-9._%+-])([A-Za-z0-9._%+-]*)@([A-Za-z0-9-])([A-Za-z0-9.-]*)(\.[A-Za-z]{2,})/g;
const PHONE = /(\+?\d{2})\d{4,9}(\d{3})\b/g;
const JWT = /eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}/g;
const KEY_VALUE = /\b(\w*(?:secret|password|passwd|token|api[_-]?key|authorization))(["']?\s*[:=]\s*["']?)[^\s"',;&}]+/gi;
const LONG_TOKEN = /\b(?:[A-Za-z0-9_-]{32,})\b/g;
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

export function maskSensitive(text: string | null | undefined): string {
  if (!text) return "";
  return text
    .replace(JWT, "••••[token]")
    .replace(KEY_VALUE, (_m, key: string, sep: string) => `${key}${sep}••••`)
    .replace(EMAIL, (_m, a: string, _b: string, c: string, _d: string, tld: string) => `${a}•••@${c}•••${tld}`)
    .replace(PHONE, (_m, head: string, tail: string) => `${head}••••${tail}`)
    // UUIDs are identifiers (resource, request, delivery ids), not credentials: keep them readable.
    .replace(LONG_TOKEN, (match) => (UUID.test(match) ? match : `${match.slice(0, 4)}••••${match.slice(-4)}`));
}

/** 203.0.113.45 -> 203.0.113.•••  |  2001:db8::1 -> 2001:db8:••• */
export function maskIp(ip: string | null | undefined): string {
  if (!ip) return "";
  if (ip.includes(".")) { const parts = ip.split("."); return parts.length === 4 ? `${parts.slice(0, 3).join(".")}.•••` : "••••"; }
  const groups = ip.split(":");
  return groups.length > 2 ? `${groups.slice(0, 2).join(":")}:•••` : "••••";
}

/** Shows only the start and end of an identifier (request ids, resource ids) so it can still be recognised. */
export function shortId(id: string | null | undefined): string {
  if (!id) return "";
  return id.length <= 13 ? id : `${id.slice(0, 8)}…${id.slice(-4)}`;
}
