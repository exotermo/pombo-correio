import { test } from "node:test";
import assert from "node:assert/strict";
import { mkdtemp, mkdir, writeFile, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import path from "node:path";
import { pairedSessionIds, restoreSessions } from "./restore.js";

const PAREADO = "1431c62e-e234-44df-baad-e9f50e0765d6";
const SEM_PAR = "2431c62e-e234-44df-baad-e9f50e0765d6";
const OUTRO_PAREADO = "3431c62e-e234-44df-baad-e9f50e0765d6";

async function pasta(): Promise<string> {
  const root = await mkdtemp(path.join(tmpdir(), "sidecar-restore-"));
  const sessao = async (id: string, creds: unknown) => {
    await mkdir(path.join(root, id));
    if (creds !== undefined) await writeFile(path.join(root, id, "creds.json"), JSON.stringify(creds));
  };
  await sessao(PAREADO, { me: { id: "5541000000000:13@s.whatsapp.net" } });
  await sessao(SEM_PAR, { me: undefined, registered: false }); // QR nunca lido
  await sessao(OUTRO_PAREADO, { me: { id: "5541111111111:2@s.whatsapp.net" } });
  await sessao("nao-e-canal", { me: { id: "x" } });              // nome que não é id de canal
  await mkdir(path.join(root, "4431c62e-e234-44df-baad-e9f50e0765d6")); // sem creds.json
  return root;
}

test("só reabre as sessões já pareadas", async () => {
  const root = await pasta();
  try {
    assert.deepEqual(await pairedSessionIds(root), [PAREADO, OUTRO_PAREADO]);
  } finally {
    await rm(root, { recursive: true, force: true });
  }
});

test("pasta de sessões inexistente não é erro", async () => {
  assert.deepEqual(await pairedSessionIds(path.join(tmpdir(), "nao-existe-" + Date.now())), []);
});

test("falha em um canal não impede os outros", async () => {
  const root = await pasta();
  const abertos: string[] = [];
  try {
    const n = await restoreSessions(root, async (id) => {
      if (id === PAREADO) throw new Error("boom");
      abertos.push(id);
    });
    assert.equal(n, 1);
    assert.deepEqual(abertos, [OUTRO_PAREADO]);
  } finally {
    await rm(root, { recursive: true, force: true });
  }
});

test("a key de editar/apagar é a da mensagem que esta sessão mandou", async () => {
  const { sentKey } = await import("./sessionManager.js");
  assert.deepEqual(sentKey("554188601100", "3EB0ABC"), {
    jid: "554188601100@s.whatsapp.net",
    key: { remoteJid: "554188601100@s.whatsapp.net", fromMe: true, id: "3EB0ABC" },
  });
});
