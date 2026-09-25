import path from "node:path";
import QRCode from "qrcode";
import makeWASocket, {
  useMultiFileAuthState,
  DisconnectReason,
  type WASocket,
} from "baileys";
import { onConnectionChange, onInboundMessage } from "./coreWebhook.js";
import { parseInboundMessage } from "./inboundFilter.js";

export type SessionStatus = "PENDING_PAIRING" | "CONNECTED" | "DISCONNECTED";

interface Session {
  sock: WASocket;
  status: SessionStatus;
  qrDataUrl: string | null;
  phoneNumber: string | null;
}

const SESSIONS_ROOT = process.env.SESSIONS_DIR ?? path.join(process.cwd(), "sessions");

// One Baileys socket per channelIdentityId (== tenant's WhatsApp number) — Baileys supports
// many concurrent sockets in one process, each with its own auth-state directory, which is
// what makes this sidecar multi-tenant without needing multiple processes.
const sessions = new Map<string, Session>();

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
      session.qrDataUrl = null;
      session.phoneNumber = state.creds.me?.phoneNumber ?? state.creds.me?.id ?? null;
      await onConnectionChange(channelIdentityId, "CONNECTED", session.phoneNumber);
    } else if (update.connection === "close") {
      const statusCode = (update.lastDisconnect?.error as { output?: { statusCode?: number } } | undefined)
        ?.output?.statusCode;
      session.status = "DISCONNECTED";
      await onConnectionChange(channelIdentityId, "DISCONNECTED", session.phoneNumber);
      if (statusCode !== DisconnectReason.loggedOut) {
        sessions.delete(channelIdentityId);
        await startSession(channelIdentityId);
      }
    }
  });

  sock.ev.on("messages.upsert", async ({ messages, type }) => {
    if (type !== "notify") return;
    for (const message of messages) {
      const event = parseInboundMessage(message);
      if (!event) continue;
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

export async function sendMessage(channelIdentityId: string, to: string, text: string): Promise<string> {
  const session = sessions.get(channelIdentityId);
  if (!session || session.status !== "CONNECTED") {
    throw new Error(`session ${channelIdentityId} is not connected`);
  }
  const jid = to.includes("@") ? to : `${to}@s.whatsapp.net`;
  const result = await session.sock.sendMessage(jid, { text });
  if (!result?.key.id) throw new Error("send returned no message id");
  return result.key.id;
}
