import assert from "node:assert/strict";
import { test } from "node:test";
import { maskIp, maskSensitive, shortId } from "../src/lib/mask.ts";
import { auditQuery, buildQuery, EMPTY_AUDIT_FILTERS, localDateToIso, pageCount } from "../src/lib/query.ts";
import { oauthCurlExample } from "../src/lib/oauth.ts";
import { relativeTime } from "../src/lib/format.ts";

test("maskSensitive hides credentials, tokens and personal data", () => {
  const text = "client_secret=abc123SECRET token: xyz789 Bearer eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.abcdefghijklmnop mail ana.silva@example.com phone +5511999998888";
  const out = maskSensitive(text);
  for (const leaked of ["abc123SECRET", "xyz789", "eyJhbGciOiJIUzI1NiJ9", "ana.silva", "999998888"]) assert.equal(out.includes(leaked), false, leaked);
  assert.match(out, /a•••@e•••\.com/);
  assert.match(out, /secret=••••/);
});

test("maskSensitive leaves ordinary text alone and tolerates empty input", () => {
  assert.equal(maskSensitive("Channel identity created"), "Channel identity created");
  assert.equal(maskSensitive(null), "");
  assert.equal(maskSensitive(""), "");
});

test("maskSensitive shortens long opaque tokens", () => {
  assert.equal(maskSensitive("k=" + "A".repeat(20) + "B".repeat(20)).includes("A".repeat(20)), false);
});

test("maskSensitive keeps UUID identifiers readable", () => {
  const id = "3399a1b2-c3d4-4e5f-8a9b-0c1d2e3f4a5b";
  assert.equal(maskSensitive(`Test event queued: ${id}`), `Test event queued: ${id}`);
});

test("maskIp and shortId", () => {
  assert.equal(maskIp("203.0.113.45"), "203.0.113.•••");
  assert.equal(maskIp("2001:db8:85a3::1"), "2001:db8:•••");
  assert.equal(maskIp(null), "");
  assert.equal(shortId("6f1c2d3e-aaaa-bbbb-cccc-1234567890ab"), "6f1c2d3e…90ab");
  assert.equal(shortId("short"), "short");
});

test("buildQuery skips empties and encodes values", () => {
  assert.equal(buildQuery({ a: 1, b: "", c: undefined, d: null, e: "x y&z", f: false }), "?a=1&e=x%20y%26z&f=false");
  assert.equal(buildQuery({}), "");
});

test("pageCount never returns less than one page", () => {
  assert.equal(pageCount(0, 25), 1);
  assert.equal(pageCount(26, 25), 2);
  assert.equal(pageCount(50, 25), 2);
  assert.equal(pageCount(5, 0), 0);
});

test("audit filters map dates to a half-open ISO range", () => {
  assert.equal(localDateToIso("nope"), undefined);
  const start = new Date(localDateToIso("2026-09-24")), end = new Date(localDateToIso("2026-09-24", true));
  assert.equal(end.getTime() - start.getTime() >= 23 * 3600_000, true);
  const query = auditQuery({ ...EMPTY_AUDIT_FILTERS, from: "2026-09-01", to: "2026-09-30", result: "DENIED", requestId: "abc" });
  assert.equal(query.result, "DENIED");
  assert.equal(query.requestId, "abc");
  assert.ok(String(query.from).endsWith("Z"));
  assert.equal(query.action, "");
});

test("oauth example never embeds a real secret", () => {
  const text = oauthCurlExample("https://api.example.com/", "hermes-abc");
  assert.match(text, /hermes-abc:\$CLIENT_SECRET/);
  assert.match(text, /https:\/\/api\.example\.com\/oauth\/token/);
  assert.equal(text.includes("//oauth"), false);
});

test("relativeTime is coarse and tolerant", () => {
  const now = Date.parse("2026-09-24T12:00:00Z");
  assert.equal(relativeTime(null, now), "nunca");
  assert.equal(relativeTime("2026-09-24T11:59:30Z", now), "agora há pouco");
  assert.equal(relativeTime("2026-09-24T11:30:00Z", now), "há 30 min");
  assert.equal(relativeTime("2026-09-24T09:00:00Z", now), "há 3 h");
  assert.equal(relativeTime("garbage", now), "—");
});

import { friendlyError } from "../src/lib/errors.ts";

test("friendlyError maps stable API codes and never leaks stack traces", () => {
  assert.match(friendlyError({ code: "forbidden", message: "operation is not allowed" }), /permissão/);
  assert.match(friendlyError({ code: "rate_limited", message: "too many requests" }), /Muitas requisições/);
  assert.equal(friendlyError({ code: "custom_code", message: "server said this" }), "server said this");
  assert.equal(friendlyError(new Error("network down")), "network down");
  assert.equal(friendlyError(42, "fallback"), "fallback");
});
