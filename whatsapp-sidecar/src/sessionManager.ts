import path from "node:path";
import QRCode from "qrcode";
import makeWASocket, {
  downloadMediaMessage,
  generateMessageIDV2,
  normalizeMessageContent,
  useMultiFileAuthState,
  DisconnectReason,
  type WASocket,
} from "baileys";
import { onConnectionChange, onInboundMessage } from "./coreWebhook.js";
import { approvalCommand, aceitarUpsert, baixarImagem, parseInboundMessage, resolverLid } from "./inboundFilter.js";
import { esperaReconexaoMs } from "./reconnect.js";
import { conferirNumero, guardarSessao } from "./repair.js";
import {
  IdsEnviados, classificarMensagemPropria, devoResponder, jidProprio, resultadoRegistro, textoConfirmacao, textoDe, textoOuvindo,
} from "./selfChat.js";

export type SessionStatus = "PENDING_PAIRING" | "CONNECTED" | "DISCONNECTED";

interface Session {
  sock: WASocket;
  status: SessionStatus;
  qrDataUrl: string | null;
  phoneNumber: string | null;
}

export const SESSIONS_ROOT = process.env.SESSIONS_DIR ?? path.join(process.cwd(), "sessions");

// One Baileys socket per channelIdentityId (== tenant's WhatsApp number) — Baileys supports
// many concurrent sockets in one process, each with its own auth-state directory, which is
// what makes this sidecar multi-tenant without needing multiple processes.
const sessions = new Map<string, Session>();
// Quedas seguidas por canal, para a espera crescente da reconexão; zera quando a sessão abre.
const quedasSeguidas = new Map<string, number>();
// Canais em reparo: os eventos do socket antigo (logout, close) não avisam o core nem agendam reconexão.
const emReparo = new Set<string>();
// Número que o canal tinha antes do reparo: o pareamento novo só vale com a MESMA conta.
const numeroEsperado = new Map<string, string>();
// Última mensagem própria vinda de outro aparelho (diagnóstico: o WhatsApp ainda entrega a este aparelho vinculado?).
const ultimaPropria = new Map<string, string>();
// Mensagens enviadas por este sidecar, para o eco delas não passar por mensagem do operador.
const enviadas = new IdsEnviados();

const selfChannel = (id: string) => process.env.WHATSAPP_SELF_APPROVAL_CHANNEL_ID === id;
const ackLigado = () => process.env.WHATSAPP_SELF_APPROVAL_ACK !== "0";
const diagnostico = () => process.env.WHATSAPP_SELF_APPROVAL_DIAGNOSTIC === "1";

/** Sends text with an id chosen beforehand, so the echo of this very message is recognized even if it arrives first. */
async function enviarTexto(sock: WASocket, jid: string, text: string): Promise<string> {
  const messageId = generateMessageIDV2(sock.user?.id);
  enviadas.add(messageId);
  const result = await sock.sendMessage(jid, { text }, { messageId });
  if (!result?.key.id) throw new Error("send returned no message id");
  enviadas.add(result.key.id);
  return result.key.id;
}

export async function startSession(channelIdentityId: string): Promise<void> {
  if (sessions.has(channelIdentityId)) return;

  const { state, saveCreds } = await useMultiFileAuthState(path.join(SESSIONS_ROOT, channelIdentityId));
  const sock = makeWASocket({ auth: state, printQRInTerminal: false });

  const session: Session = { sock, status: "PENDING_PAIRING", qrDataUrl: null, phoneNumber: null };
  sessions.set(channelIdentityId, session);
  // events of a socket that was already replaced (repair, reconnect) must not touch the current one
  const atual = () => sessions.get(channelIdentityId) === session;

  sock.ev.on("creds.update", saveCreds);

  sock.ev.on("connection.update", async (update) => {
    if (!atual() || emReparo.has(channelIdentityId)) return;
    if (update.qr) {
      session.qrDataUrl = await QRCode.toDataURL(update.qr);
    }
    if (update.connection === "open") {
      const esperado = numeroEsperado.get(channelIdentityId);
      if (esperado && conferirNumero(esperado, state.creds.me?.id) === "OUTRO") {
        // só o código e o id do canal, nunca os números
        console.warn(`whatsapp session ${channelIdentityId} repair NUMBER_MISMATCH: another account was scanned; unlinking it and showing a new QR`);
        void recomecarPareamento(channelIdentityId, session, "numero-errado");
        return;
      }
      numeroEsperado.delete(channelIdentityId);
      session.status = "CONNECTED";
      quedasSeguidas.delete(channelIdentityId);
      session.qrDataUrl = null;
      session.phoneNumber = state.creds.me?.phoneNumber ?? state.creds.me?.id ?? null;
      await onConnectionChange(channelIdentityId, "CONNECTED", session.phoneNumber);
    } else if (update.connection === "close") {
      const statusCode = (update.lastDisconnect?.error as { output?: { statusCode?: number } } | undefined)
        ?.output?.statusCode;
      session.status = "DISCONNECTED";
      await onConnectionChange(channelIdentityId, "DISCONNECTED", session.phoneNumber);
      if (statusCode !== DisconnectReason.loggedOut) {
        const queda = (quedasSeguidas.get(channelIdentityId) ?? 0) + 1;
        quedasSeguidas.set(channelIdentityId, queda);
        const espera = esperaReconexaoMs(queda);
        // só o código e o id do canal: nunca JID, número ou texto (igual ao resto do sidecar)
        console.warn(`whatsapp session ${channelIdentityId} closed statusCode=${statusCode ?? "n/a"} fall=${queda} retry in ${espera}ms`);
        // a sessão fica no mapa como DISCONNECTED enquanto espera (o status segue respondendo, em vez de 404)
        setTimeout(() => {
          if (!atual()) return; // a repair (or another restart) already replaced this session
          sessions.delete(channelIdentityId);
          void startSession(channelIdentityId).catch((err: unknown) => {
            console.error(`whatsapp session ${channelIdentityId} restart failed: ${err instanceof Error ? err.message : "unknown"}`);
          });
        }, espera);
      } else {
        quedasSeguidas.delete(channelIdentityId);
        console.warn(`whatsapp session ${channelIdentityId} logged out (statusCode=${statusCode}): needs a new pairing`);
      }
    }
  });

  if (selfChannel(channelIdentityId) && diagnostico()) {
    console.info("selfApprovalDiagnostic", JSON.stringify({ channelIdentityId, phase: "LISTENING" }));
    sock.ev.on("messaging-history.set", ({ messages, isLatest }) => {
      console.info("selfApprovalDiagnostic", JSON.stringify({ channelIdentityId, phase: "HISTORY", count: messages.length, isLatest }));
    });
    sock.ev.on("messages.update", (updates) => {
      console.info("selfApprovalDiagnostic", JSON.stringify({ channelIdentityId, phase: "UPDATE", count: updates.length }));
    });
  }

  sock.ev.on("messages.upsert", async ({ messages, type }) => {
    if (!atual()) return;
    const selfEnabled = selfChannel(channelIdentityId);
    if (selfEnabled && diagnostico()) {
      console.info("selfApprovalDiagnostic", JSON.stringify({
        channelIdentityId, phase: "UPSERT", type, count: messages.length,
        own: messages.filter(message => message.key.fromMe === true).length,
        content: messages.filter(message => Boolean(message.message)).length
      }));
    }
    for (const message of messages) {
      const self = selfEnabled ? sock.user ?? state.creds.me ?? undefined : undefined;
      let responderComando = false;
      if (message.key.fromMe) {
        if (enviadas.has(message.key.id)) continue; // the echo of something this sidecar sent
        message.message = normalizeMessageContent(message.message);
        if (!message.message?.protocolMessage) ultimaPropria.set(channelIdentityId, new Date().toISOString());
        if (selfEnabled) {
          const tipo = classificarMensagemPropria(message, self);
          if (tipo !== "PROTOCOLO") console.info("selfApproval", JSON.stringify({ channelIdentityId, upsert: type, tipo }));
          const responder = ackLigado() && devoResponder(type, message.messageTimestamp);
          if (tipo === "TESTE") {
            if (responder) await responderNoChatProprio(sock, self, textoOuvindo(new Date()), channelIdentityId);
            continue; // the test never goes to the core
          }
          responderComando = tipo === "COMANDO" && responder;
        }
      }
      if (!aceitarUpsert(type, message)) continue;   // "append" recente = chegou enquanto o sidecar estava fora
      const parsed = parseInboundMessage(message, self);
      if (!parsed) continue;
      const from = await resolverLid(parsed.from, (lid) => sock.signalRepository.lidMapping.getPNForLID(lid));
      const attachments = await baixarImagem(parsed, () => downloadMediaMessage(message, "buffer", {}), channelIdentityId);
      if (!parsed.text && attachments.length === 0) continue; // a photo we could not keep and no caption: nothing to forward
      const event = { externalMessageId: parsed.externalMessageId, from, text: parsed.text, ...(attachments.length ? { attachments } : {}),
        ...(parsed.sentAt ? { sentAt: parsed.sentAt } : {}) };
      // await'd deliberately: a failed delivery here is logged (sanitized — see
      // coreWebhook.postToCore, which never prints token/JID/text) and swallowed, not
      // retried in-process. There is no in-memory retry queue in this slice; a lost webhook
      // here is a known limitation (see README) until an outbox/Redis-backed retry lands.
      const resultado = await onInboundMessage(channelIdentityId, event);
      // the operator sees right away whether the command was received; no answer at all = this device no longer hears them
      if (responderComando)
        await responderNoChatProprio(sock, self, textoConfirmacao(resultadoRegistro(resultado), textoDe(message) ?? ""), channelIdentityId);
    }
  });
}

async function responderNoChatProprio(sock: WASocket, self: { id: string } | undefined, text: string, channelIdentityId: string): Promise<void> {
  const jid = jidProprio(self);
  if (!jid) return;
  try {
    await enviarTexto(sock, jid, text);
  } catch (error) {
    console.error(`selfApproval reply [${channelIdentityId}] failed:`, error instanceof Error ? error.message : "unknown error");
  }
}

/** Drops a socket for good: optionally unlinks the device, stops saving its credentials and closes the connection. */
async function largarSocket(session: Session, logout: boolean): Promise<"done" | "skipped"> {
  let resultado: "done" | "skipped" = "skipped";
  if (logout) {
    try {
      // removes this device from the phone's "Linked devices" list
      await Promise.race([session.sock.logout(), new Promise((_, rej) => setTimeout(() => rej(new Error("timeout")), 15000))]);
      resultado = "done";
    } catch {
      resultado = "skipped";
    }
  }
  session.sock.ev.removeAllListeners("creds.update");
  try { session.sock.end(undefined); } catch { /* already closed */ }
  return resultado;
}

async function recomecarPareamento(channelIdentityId: string, session: Session, sufixo: string): Promise<void> {
  emReparo.add(channelIdentityId);
  try {
    await largarSocket(session, true);
    if (sessions.get(channelIdentityId) === session) sessions.delete(channelIdentityId);
    await guardarSessao(SESSIONS_ROOT, channelIdentityId, new Date(), sufixo);
  } finally {
    emReparo.delete(channelIdentityId);
  }
  await startSession(channelIdentityId).catch((err: unknown) => {
    console.error(`whatsapp session ${channelIdentityId} restart failed: ${err instanceof Error ? err.message : "unknown"}`);
  });
}

/**
 * Re-pairs the SAME channel: unlinks the current device (when it is still connected), keeps its credentials under
 * .reparo and opens a new session that shows a fresh QR. Afterwards only the same WhatsApp account is accepted.
 */
export async function repairSession(channelIdentityId: string, expectedPhoneNumber?: string | null): Promise<{ logout: "done" | "skipped" }> {
  if (emReparo.has(channelIdentityId)) throw new Error("repair already in progress");
  emReparo.add(channelIdentityId);
  let logout: "done" | "skipped" = "skipped";
  try {
    const session = sessions.get(channelIdentityId);
    if (session) {
      logout = await largarSocket(session, session.status === "CONNECTED");
      sessions.delete(channelIdentityId);
    }
    quedasSeguidas.delete(channelIdentityId);
    await guardarSessao(SESSIONS_ROOT, channelIdentityId, new Date());
    if (expectedPhoneNumber) numeroEsperado.set(channelIdentityId, expectedPhoneNumber);
    else numeroEsperado.delete(channelIdentityId);
  } finally {
    emReparo.delete(channelIdentityId);
  }
  console.warn(`whatsapp session ${channelIdentityId} repair started logout=${logout}`);
  await startSession(channelIdentityId);
  return { logout };
}

export function getStatus(channelIdentityId: string): { status: SessionStatus; qrCode: string | null; phoneNumber: string | null; lastSelfMessageAt: string | null } | null {
  const session = sessions.get(channelIdentityId);
  if (!session) return null;
  return { status: session.status, qrCode: session.qrDataUrl, phoneNumber: session.phoneNumber,
    lastSelfMessageAt: ultimaPropria.get(channelIdentityId) ?? null };
}

export interface OutgoingAttachment {
  filename: string;
  mimetype: string;
  content: Buffer;
}

// Text, or documents: one WhatsApp message per file, the text as the caption of the first. Returns the id of the
// first message sent (the one the core records).
export async function sendMessage(channelIdentityId: string, to: string, text: string, attachments: OutgoingAttachment[] = []): Promise<string> {
  const session = sessions.get(channelIdentityId);
  if (!session || session.status !== "CONNECTED") {
    throw new Error(`session ${channelIdentityId} is not connected`);
  }
  if (selfChannel(channelIdentityId) && approvalCommand(text))
    throw new Error("approval commands are reserved for the operator on this channel");
  const jid = to.includes("@") ? to : `${to}@s.whatsapp.net`;
  if (attachments.length === 0) {
    return enviarTexto(session.sock, jid, text);
  }
  let firstId: string | undefined;
  for (const [i, file] of attachments.entries()) {
    const caption = i === 0 && text ? { caption: text } : {};
    // a video plays inside the chat; everything else goes as a document (keeps the file name, e.g. the PDF)
    const content = file.mimetype === "video/mp4"
      ? { video: file.content, mimetype: file.mimetype, ...caption }
      : { document: file.content, mimetype: file.mimetype, fileName: file.filename, ...caption };
    const messageId = generateMessageIDV2(session.sock.user?.id);
    enviadas.add(messageId);
    const result = await session.sock.sendMessage(jid, content, { messageId });
    if (!result?.key.id) throw new Error("send returned no message id");
    enviadas.add(result.key.id);
    firstId ??= result.key.id;
  }
  return firstId as string;
}

// Edit / delete-for-everyone of a message THIS session sent. WhatsApp itself bounds them (edit ~15 min, delete ~2 days);
// past that it silently ignores the request, so the core enforces the edit window before calling here.
export function sentKey(to: string, externalMessageId: string) {
  const jid = to.includes("@") ? to : `${to}@s.whatsapp.net`;
  return { jid, key: { remoteJid: jid, fromMe: true, id: externalMessageId } };
}

export async function editMessage(channelIdentityId: string, to: string, externalMessageId: string, text: string): Promise<void> {
  const session = sessions.get(channelIdentityId);
  if (!session || session.status !== "CONNECTED") throw new Error(`session ${channelIdentityId} is not connected`);
  if (selfChannel(channelIdentityId) && approvalCommand(text))
    throw new Error("approval commands are reserved for the operator on this channel");
  const { jid, key } = sentKey(to, externalMessageId);
  await session.sock.sendMessage(jid, { text, edit: key });
}

export async function deleteMessage(channelIdentityId: string, to: string, externalMessageId: string): Promise<void> {
  const session = sessions.get(channelIdentityId);
  if (!session || session.status !== "CONNECTED") throw new Error(`session ${channelIdentityId} is not connected`);
  const { jid, key } = sentKey(to, externalMessageId);
  await session.sock.sendMessage(jid, { delete: key });
}
