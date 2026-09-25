import assert from "node:assert/strict";
import { test } from "node:test";
import { readJsonOrVoid } from "../src/api/response.ts";

test("accepts an empty 202 response after an IPP test print", async () => {
  assert.equal(await readJsonOrVoid(new Response(null, { status: 202 })), undefined);
});

test("accepts an empty 204 response after deletion", async () => {
  assert.equal(await readJsonOrVoid(new Response(null, { status: 204 })), undefined);
});

test("preserves JSON responses for normal API calls", async () => {
  const value = await readJsonOrVoid(new Response(JSON.stringify({ id: "channel-1" }), {
    status: 200, headers: { "Content-Type": "application/json" },
  }));
  assert.deepEqual(value, { id: "channel-1" });
});
