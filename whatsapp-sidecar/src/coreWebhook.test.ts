import { test } from "node:test";
import assert from "node:assert/strict";

// CORE_INTERNAL_BASE_URL is read once at module load, so it must be set before the dynamic
// import below — this is why this test file doesn't import coreWebhook.js at the top level.
process.env.CORE_INTERNAL_BASE_URL = "http://core.invalid.test";
process.env.SIDECAR_INTERNAL_TOKEN = "test-token";

const { onInboundMessage } = await import("./coreWebhook.js");

function withMockedFetch<T>(impl: typeof fetch, run: () => Promise<T>): Promise<T> {
  const original = globalThis.fetch;
  globalThis.fetch = impl;
  return run().finally(() => {
    globalThis.fetch = original;
  });
}

test("retries a transient failure and succeeds once the core recovers", async () => {
  let calls = 0;
  await withMockedFetch(
    (async () => {
      calls++;
      if (calls < 3) throw new Error("connection refused");
      return new Response(null, { status: 202 });
    }) as typeof fetch,
    () => onInboundMessage("chan-1", { externalMessageId: "m1", from: "5511888888888@s.whatsapp.net", text: "oi" }),
  );
  assert.equal(calls, 3, "expected exactly 3 attempts: two failures then a success");
});

test("gives up after the bounded number of attempts (not infinite retry)", async () => {
  let calls = 0;
  await withMockedFetch(
    (async () => {
      calls++;
      throw new Error("connection refused");
    }) as typeof fetch,
    () => onInboundMessage("chan-1", { externalMessageId: "m2", from: "5511888888888@s.whatsapp.net", text: "oi" }),
  );
  assert.equal(calls, 3, "expected the retry loop to stop at MAX_ATTEMPTS, not retry forever");
});

test("does not retry on the first successful attempt", async () => {
  let calls = 0;
  await withMockedFetch(
    (async () => {
      calls++;
      return new Response(null, { status: 202 });
    }) as typeof fetch,
    () => onInboundMessage("chan-1", { externalMessageId: "m3", from: "5511888888888@s.whatsapp.net", text: "oi" }),
  );
  assert.equal(calls, 1);
});

test("reports ok and duplicate from the core answer", async () => {
  const fresh = await withMockedFetch(
    (async () => new Response(JSON.stringify({ duplicate: false }), { status: 202 })) as typeof fetch,
    () => onInboundMessage("chan-1", { externalMessageId: "m4", from: "5511888888888", text: "oi" }),
  );
  assert.deepEqual(fresh, { ok: true, duplicate: false });
  const again = await withMockedFetch(
    (async () => new Response(JSON.stringify({ duplicate: true }), { status: 202 })) as typeof fetch,
    () => onInboundMessage("chan-1", { externalMessageId: "m4", from: "5511888888888", text: "oi" }),
  );
  assert.deepEqual(again, { ok: true, duplicate: true });
});

test("reports failure after the bounded retries", async () => {
  const result = await withMockedFetch(
    (async () => new Response(null, { status: 503 })) as typeof fetch,
    () => onInboundMessage("chan-1", { externalMessageId: "m5", from: "5511888888888", text: "oi" }),
  );
  assert.deepEqual(result, { ok: false, duplicate: false });
});
