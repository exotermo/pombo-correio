import { test } from "node:test";
import assert from "node:assert/strict";
import type { AddressInfo } from "node:net";
import { createApp } from "./app.js";

async function withServer(internalToken: string, run: (baseUrl: string) => Promise<void>): Promise<void> {
  const server = createApp(internalToken).listen(0);
  try {
    await new Promise<void>((resolve) => server.once("listening", resolve));
    const { port } = server.address() as AddressInfo;
    await run(`http://127.0.0.1:${port}`);
  } finally {
    server.close();
  }
}

test("health check requires no token", async () => {
  await withServer("secret-token", async (baseUrl) => {
    const response = await fetch(`${baseUrl}/health`);
    assert.equal(response.status, 200);
  });
});

test("session status route rejects missing token", async () => {
  await withServer("secret-token", async (baseUrl) => {
    const response = await fetch(`${baseUrl}/sessions/11111111-1111-1111-1111-111111111111/status`);
    assert.equal(response.status, 401);
  });
});

test("session start route rejects wrong token", async () => {
  await withServer("secret-token", async (baseUrl) => {
    const response = await fetch(`${baseUrl}/sessions/11111111-1111-1111-1111-111111111111/start`, {
      method: "POST",
      headers: { "X-Internal-Token": "wrong-token" },
    });
    assert.equal(response.status, 401);
  });
});

test("session messages route rejects missing token", async () => {
  await withServer("secret-token", async (baseUrl) => {
    const response = await fetch(`${baseUrl}/sessions/11111111-1111-1111-1111-111111111111/messages`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ to: "5511888888888", text: "oi" }),
    });
    assert.equal(response.status, 401);
  });
});

test("session status route accepts the correct token (past auth, 404 for unknown session)", async () => {
  await withServer("secret-token", async (baseUrl) => {
    const response = await fetch(`${baseUrl}/sessions/11111111-1111-1111-1111-111111111111/status`, {
      headers: { "X-Internal-Token": "secret-token" },
    });
    assert.equal(response.status, 404);
  });
});

test("attachments are parsed from base64 and malformed ones are rejected", async () => {
  const { parseAttachments } = await import("./app.js");
  assert.deepEqual(parseAttachments(undefined), []);
  const files = parseAttachments([{ filename: "fogo.pdf", mimetype: "application/pdf", contentBase64: "AQID" }]);
  assert.equal(files?.[0].content.length, 3);
  assert.equal(parseAttachments([{ filename: "x.pdf" }]), null);
  assert.equal(parseAttachments("nope"), null);
});

const SESSAO = "11111111-1111-1111-1111-111111111111";

test("edit/delete exigem token, destino e id válido; sessão inexistente = 502 sem derrubar", async () => {
  await withServer("secret-token", async (baseUrl) => {
    const h = { "Content-Type": "application/json", "X-Internal-Token": "secret-token" };
    const semToken = await fetch(`${baseUrl}/sessions/${SESSAO}/messages/ABC123/edit`, {
      method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ to: "5541", text: "x" }) });
    assert.equal(semToken.status, 401);
    const idRuim = await fetch(`${baseUrl}/sessions/${SESSAO}/messages/..%2Fx/edit`, { method: "POST", headers: h, body: JSON.stringify({ to: "5541", text: "x" }) });
    assert.equal(idRuim.status, 400);
    const semTexto = await fetch(`${baseUrl}/sessions/${SESSAO}/messages/ABC123/edit`, { method: "POST", headers: h, body: JSON.stringify({ to: "5541" }) });
    assert.equal(semTexto.status, 400);
    const edit = await fetch(`${baseUrl}/sessions/${SESSAO}/messages/ABC123/edit`, { method: "POST", headers: h, body: JSON.stringify({ to: "5541", text: "50%" }) });
    assert.equal(edit.status, 502);
    const del = await fetch(`${baseUrl}/sessions/${SESSAO}/messages/ABC123/delete`, { method: "POST", headers: h, body: JSON.stringify({ to: "5541" }) });
    assert.equal(del.status, 502);
  });
});
