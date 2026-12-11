import type { WAMessage } from "baileys";
import { approvalCommand, digitosDoJid, selfApprovalReason } from "./inboundFilter.js";

// Conversation of the operator with themself on the self-approval channel. Pure functions only — the session wires them
// to the socket. Nothing here logs or returns the text or the phone number.

export type TipoMensagemPropria = "COMANDO" | "TESTE" | "PROTOCOLO" | "OUTRA" | "NAO_E_CHAT_PROPRIO" | "SEM_IDENTIDADE";
export type ResultadoRegistro = "REGISTRADO" | "DUPLICADO" | "FALHA";

/** "POMBO TESTE": the operator asks whether the channel still hears them. Answered here, never forwarded to the core. */
export function ehTeste(text: string | null | undefined): boolean {
  return !!text && /^pombo\s+teste$/i.test(text.trim());
}

export function textoDe(message: WAMessage): string | undefined {
  return message.message?.conversation ?? message.message?.extendedTextMessage?.text ?? undefined;
}

/** What an own message (key.fromMe) on the self-approval channel is. Expects the content already normalized. */
export function classificarMensagemPropria(message: WAMessage, self?: { id: string; lid?: string }): TipoMensagemPropria {
  // history sync, app-state keys and similar arrive as own "messages" of the self chat: never the operator typing
  if (message.message?.protocolMessage) return "PROTOCOLO";
  const reason = selfApprovalReason(message, self);
  switch (reason) {
    case "ACCEPTED": return "COMANDO";
    case "NOT_APPROVAL_COMMAND": return ehTeste(textoDe(message)) ? "TESTE" : "OUTRA";
    case "NOT_SELF_CHAT":
    case "PEER_MISSING": return "NAO_E_CHAT_PROPRIO";
    case "SELF_ID_MISSING":
    case "SELF_PHONE_UNKNOWN": return "SEM_IDENTIDADE";
    default: return "OUTRA";
  }
}

/** Only answer what the operator just did: a live message, or one delivered right after a reconnect. */
export const MAX_ATRASO_RESPOSTA_MS = 10 * 60 * 1000;

export function devoResponder(type: string, messageTimestamp: unknown, agoraMs = Date.now()): boolean {
  if (type === "notify") return true;
  if (type !== "append") return false;
  const n = messageTimestamp === null || messageTimestamp === undefined ? NaN
    : typeof messageTimestamp === "number" ? messageTimestamp : Number((messageTimestamp as { toString(): string }).toString());
  return Number.isFinite(n) && n > 0 && agoraMs - n * 1000 <= MAX_ATRASO_RESPOSTA_MS;
}

/** "APROVAR 3414aecb-…" → { verbo: "APROVAR", curto: "3414aecb" }. */
export function resumoComando(command: string): { verbo: string; curto: string } {
  const [verbo = "", id = ""] = command.trim().split(/\s+/);
  return { verbo: verbo.toUpperCase(), curto: id.slice(0, 8).toLowerCase() };
}

/** The receipt sent back to the self chat. Never repeats the full command, so it can never be read as one. */
export function textoConfirmacao(resultado: ResultadoRegistro, command: string): string {
  const { verbo, curto } = resumoComando(command);
  if (resultado === "REGISTRADO") return `✅ Pombo recebeu ${verbo} ${curto}. A decisão segue para o Arara.`;
  if (resultado === "DUPLICADO") return `ℹ️ Pombo já tinha recebido esse comando (${curto}).`;
  return `⚠️ Pombo não conseguiu registrar o comando (${curto}). Tente de novo em alguns minutos.`;
}

export function textoOuvindo(agora: Date): string {
  const hora = new Intl.DateTimeFormat("pt-BR", { timeZone: "America/Sao_Paulo", hour: "2-digit", minute: "2-digit" }).format(agora);
  return `🕊️ Pombo ouvindo — ${hora}`;
}

export function resultadoRegistro(r: { ok: boolean; duplicate: boolean }): ResultadoRegistro {
  return !r.ok ? "FALHA" : r.duplicate ? "DUPLICADO" : "REGISTRADO";
}

/** Where to answer: the operator's own chat by phone number (the same address the approval requests are sent to). */
export function jidProprio(self?: { id: string }): string | null {
  const digitos = digitosDoJid(self?.id);
  return digitos ? `${digitos}@s.whatsapp.net` : null;
}

/** Ids of the messages this sidecar sent, so their echo is not taken for the operator. Bounded: oldest go first. */
export class IdsEnviados {
  private readonly ids = new Set<string>();
  constructor(private readonly limite = 500) {}
  add(id: string | null | undefined): void {
    if (!id) return;
    this.ids.add(id);
    while (this.ids.size > this.limite) this.ids.delete(this.ids.values().next().value as string);
  }
  has(id: string | null | undefined): boolean {
    return !!id && this.ids.has(id);
  }
}

/** Guard used by tests: none of the replies may ever look like a command. */
export function respostaSegura(text: string): boolean {
  return !approvalCommand(text) && !ehTeste(text);
}
