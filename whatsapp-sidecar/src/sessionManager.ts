import path from "node:path";
import QRCode from "qrcode";
import makeWASocket, {
  downloadMediaMessage,
  normalizeMessageContent,
  useMultiFileAuthState,
  DisconnectReason,
  type WASocket,
} from "baileys";
import { onConnectionChange, onInboundMessage } from "./coreWebhook.js";
import { selfApprovalReason, approvalCommand, aceitarUpsert, baixarImagem, parseInboundMessage, resolverLid } from "./inboundFilter.js";
import { esperaReconexaoMs } from "./reconnect.js";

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

export async function startSession(channelIdentityId: string): Promise<void> {
  if (sessions.has(channelIdentityId)) return;

  const { state, saveCreds } = await useMultiFileAuthState(path.join(SESSIONS_ROOT, channelIdentityId));
  const sock = makeWASocket({ auth: state, printQRInTerminal: false });

  const session: Session = { sock, status: "PENDING_PAIRING", qrDataUrl: null, phoneNumber: null };
  sessions.set(channelIdentityId, session);

  sock.ev.on("creds.update", saveCreds);

  sock.ev.on("connection.update", async (update) => {
    if (update.qr) {
      session.qrDataUrl = await QRCode.toDataURL(update.qr);
    }
    if (update.connection === "open") {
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

  const diagnoseSelf = process.env.WHATSAPP_SELF_APPROVAL_CHANNEL_ID === channelIdentityId;
  if (diagnoseSelf) {
    console.info("selfApprovalDiagnostic", JSON.stringify({ channelIdentityId, phase: "LISTENING" }));
    sock.ev.on("messaging-history.set", ({ messages, isLatest }) => {
      console.info("selfApprovalDiagnostic", JSON.stringify({ channelIdentityId, phase: "HISTORY", count: messages.length, isLatest }));
    });
    sock.ev.on("messages.update", (updates) => {
      console.info("selfApprovalDiagnostic", JSON.stringify({ channelIdentityId, phase: "UPDATE", count: updates.length }));
    });
  }

  sock.ev.on("messages.upsert", async ({ messages, type }) => {
    if (diagnoseSelf) {
      console.info("selfApprovalDiagnostic", JSON.stringify({
        channelIdentityId, phase: "UPSERT", type, count: messages.length,
        own: messages.filter(message => message.key.fromMe === true).length,
        content: messages.filter(message => Boolean(message.message)).length
      }));
    }
    for (const message of messages) {
      const selfEnabled = process.env.WHATSAPP_SELF_APPROVAL_CHANNEL_ID === channelIdentityId;
      const self = selfEnabled ? sock.user ?? state.creds.me ?? undefined : undefined;
      if (selfEnabled && message.key.fromMe) {
        message.message = normalizeMessageContent(message.message);
        const reason = aceitarUpsert(type, message) ? selfApprovalReason(message, self) : "UPSERT_IGNORED";
        console.info("selfApproval", JSON.stringify({ channelIdentityId, upsert: type, reason }));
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
      await onInboundMessage(channelIdentityId, event);
    }
  });
}

export function getStatus(channelIdentityId: string): { status: SessionStatus; qrCode: string | null; phoneNumber: string | null } | null {
  const session = sessions.get(channelIdentityId);
  if (!session) return null;
  return { status: session.status, qrCode: session.qrDataUrl, phoneNumber: session.phoneNumber };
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
  if (process.env.WHATSAPP_SELF_APPROVAL_CHANNEL_ID === channelIdentityId && approvalCommand(text))
    throw new Error("approval commands are reserved for the operator on this channel");
  const jid = to.includes("@") ? to : `${to}@s.whatsapp.net`;
  if (attachments.length === 0) {
    const result = await session.sock.sendMessage(jid, { text });
    if (!result?.key.id) throw new Error("send returned no message id");
    return result.key.id;
  }
  let firstId: string | undefined;
  for (const [i, file] of attachments.entries()) {
    const caption = i === 0 && text ? { caption: text } : {};
    // a video plays inside the chat; everything else goes as a document (keeps the file name, e.g. the PDF)
    const content = file.mimetype === "video/mp4"
      ? { video: file.content, mimetype: file.mimetype, ...caption }
      : { document: file.content, mimetype: file.mimetype, fileName: file.filename, ...caption };
    const result = await session.sock.sendMessage(jid, content);
    if (!result?.key.id) throw new Error("send returned no message id");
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
  if (process.env.WHATSAPP_SELF_APPROVAL_CHANNEL_ID === channelIdentityId && approvalCommand(text))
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
