import { chmod, mkdir, readdir, rename, rm, stat } from "node:fs/promises";
import path from "node:path";
import { digitosDoJid } from "./inboundFilter.js";

// Re-pairing the SAME channel: the old credentials are kept aside (never deleted on the spot), the channel id stays the
// same, so messages, history and integrations that point at it keep working.

export const PASTA_REPARO = ".reparo";
export const BACKUPS_POR_CANAL = 3;
export const CHANNEL_ID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

function carimbo(agora: Date): string {
  const p = (n: number) => String(n).padStart(2, "0");
  return `${agora.getUTCFullYear()}${p(agora.getUTCMonth() + 1)}${p(agora.getUTCDate())}-` +
    `${p(agora.getUTCHours())}${p(agora.getUTCMinutes())}${p(agora.getUTCSeconds())}`;
}

/**
 * Moves root/<id> to root/.reparo/<id>-<UTC stamp>[-<sufixo>] (mode 700) and keeps only the newest BACKUPS_POR_CANAL
 * backups of that channel. Returns the backup path, or null when there was nothing to keep. restore.ts only reopens
 * directories named like a channel id, so nothing under .reparo is ever reopened.
 */
export async function guardarSessao(root: string, id: string, agora: Date, sufixo?: string): Promise<string | null> {
  if (!CHANNEL_ID.test(id)) throw new Error("invalid channel id");
  const origem = path.join(root, id);
  try {
    if (!(await stat(origem)).isDirectory()) return null;
  } catch {
    return null;
  }
  const pasta = path.join(root, PASTA_REPARO);
  await mkdir(pasta, { recursive: true, mode: 0o700 });
  await chmod(pasta, 0o700);
  let destino = path.join(pasta, `${id}-${carimbo(agora)}${sufixo ? `-${sufixo}` : ""}`);
  for (let n = 2; await existe(destino); n++) destino = path.join(pasta, `${id}-${carimbo(agora)}${sufixo ? `-${sufixo}` : ""}-${n}`);
  await rename(origem, destino);
  await chmod(destino, 0o700);
  await podar(pasta, id);
  return destino;
}

async function existe(p: string): Promise<boolean> {
  try { await stat(p); return true; } catch { return false; }
}

async function podar(pasta: string, id: string): Promise<void> {
  const deste = (await readdir(pasta)).filter((nome) => nome.startsWith(`${id}-`)).sort();
  for (const velho of deste.slice(0, Math.max(0, deste.length - BACKUPS_POR_CANAL)))
    await rm(path.join(pasta, velho), { recursive: true, force: true });
}

/** Phone digits of "5541…", "+5541…", "5541…@s.whatsapp.net" or "5541…:12@s.whatsapp.net"; null for anything else (LIDs too). */
export function digitosTelefone(valor: string | null | undefined): string | null {
  if (!valor) return null;
  const simples = /^\+?(\d{8,15})$/.exec(valor);
  if (simples) return simples[1];
  return digitosDoJid(valor);
}

/**
 * Did the operator scan with the number this channel already had? "indefinido" when there is nothing to compare (a
 * channel never paired, or a reference that is not a phone): the repair then accepts the account that was scanned.
 */
export function conferirNumero(esperado: string | null | undefined, conectado: string | null | undefined): "MESMO" | "OUTRO" | "INDEFINIDO" {
  const a = digitosTelefone(esperado);
  const b = digitosTelefone(conectado);
  if (!a || !b) return "INDEFINIDO";
  return a === b ? "MESMO" : "OUTRO";
}
