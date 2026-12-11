import { test } from "node:test";
import assert from "node:assert/strict";
import { mkdir, mkdtemp, readdir, stat, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import path from "node:path";
import { BACKUPS_POR_CANAL, PASTA_REPARO, conferirNumero, digitosTelefone, guardarSessao } from "./repair.js";
import { pairedSessionIds } from "./restore.js";

const ID = "2310a024-1920-4100-a854-9485e7ab8520";

async function sessaoPareada(root: string, id = ID): Promise<void> {
  await mkdir(path.join(root, id), { recursive: true });
  await writeFile(path.join(root, id, "creds.json"), JSON.stringify({ me: { id: "5541999999999:12@s.whatsapp.net" } }));
}

test("keeps the old session under .reparo (mode 700) and frees the channel directory", async () => {
  const root = await mkdtemp(path.join(tmpdir(), "reparo-"));
  await sessaoPareada(root);
  const destino = await guardarSessao(root, ID, new Date("2026-12-11T02:30:00Z"));
  assert.equal(destino, path.join(root, PASTA_REPARO, `${ID}-20261211-023000`));
  await assert.rejects(stat(path.join(root, ID)));
  assert.equal((await stat(destino!)).mode & 0o777, 0o700);
  assert.equal((await stat(path.join(root, PASTA_REPARO))).mode & 0o777, 0o700);
  assert.ok((await readdir(destino!)).includes("creds.json"));
});

test("a backup is never reopened as a session on boot", async () => {
  const root = await mkdtemp(path.join(tmpdir(), "reparo-"));
  await sessaoPareada(root);
  await guardarSessao(root, ID, new Date());
  await sessaoPareada(root, "11111111-1111-1111-1111-111111111111");
  assert.deepEqual(await pairedSessionIds(root), ["11111111-1111-1111-1111-111111111111"]);
});

test(`keeps only the newest ${BACKUPS_POR_CANAL} backups of a channel`, async () => {
  const root = await mkdtemp(path.join(tmpdir(), "reparo-"));
  for (let i = 0; i < 5; i++) {
    await sessaoPareada(root);
    await guardarSessao(root, ID, new Date(Date.UTC(2026, 11, 11, 2, 30, i)), i === 4 ? "numero-errado" : undefined);
  }
  const restantes = (await readdir(path.join(root, PASTA_REPARO))).sort();
  assert.deepEqual(restantes, [`${ID}-20261211-023002`, `${ID}-20261211-023003`, `${ID}-20261211-023004-numero-errado`]);
});

test("same second twice does not overwrite", async () => {
  const root = await mkdtemp(path.join(tmpdir(), "reparo-"));
  const agora = new Date("2026-12-11T02:30:00Z");
  await sessaoPareada(root); await guardarSessao(root, ID, agora);
  await sessaoPareada(root); const segundo = await guardarSessao(root, ID, agora);
  assert.equal(path.basename(segundo!), `${ID}-20261211-023000-2`);
});

test("nothing to keep → null; an id that is not a channel id is refused", async () => {
  const root = await mkdtemp(path.join(tmpdir(), "reparo-"));
  assert.equal(await guardarSessao(root, ID, new Date()), null);
  await assert.rejects(guardarSessao(root, "..", new Date()));
});

test("number check compares phone digits only", () => {
  assert.equal(conferirNumero("5541999999999", "5541999999999:12@s.whatsapp.net"), "MESMO");
  assert.equal(conferirNumero("5541999999999:3@s.whatsapp.net", "5541999999999@s.whatsapp.net"), "MESMO");
  assert.equal(conferirNumero("5541999999999", "5511888888888:4@s.whatsapp.net"), "OUTRO");
  assert.equal(conferirNumero(null, "5511888888888@s.whatsapp.net"), "INDEFINIDO");
  assert.equal(conferirNumero("123456789012345@lid", "5511888888888@s.whatsapp.net"), "INDEFINIDO");
  assert.equal(digitosTelefone("+5541999999999"), "5541999999999");
  assert.equal(digitosTelefone("abc"), null);
});
