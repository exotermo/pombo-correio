import type { WAMessage } from "baileys";
import type { InboundAttachmentPayload } from "./coreWebhook.js";

export interface InboundEvent {
  externalMessageId: string;
  from: string;
  text: string;
  // a photo to download (the bytes are fetched by the session, not here — this stays a pure function)
  image?: { mimetype: string; fileLength: number };
  // when the person sent it (WhatsApp's own timestamp, ISO-8601) — lets the consumer see a reply is late
  sentAt?: string;
}

/** Messages that arrived while the sidecar was down come as "append"; older than this they are history, not a request. */
export const MAX_ATRASO_APPEND_MS = 12 * 60 * 60 * 1000;

/** WhatsApp's messageTimestamp (seconds, number or Long) → epoch ms; null when absent. */
export function timestampMs(ts: unknown): number | null {
  if (ts === null || ts === undefined) return null;
  const n = typeof ts === "number" ? ts : Number((ts as { toString(): string }).toString());
  return Number.isFinite(n) && n > 0 ? n * 1000 : null;
}

/**
 * Should an upsert of this type be forwarded? "notify" = live message. "append" = also what the phone delivered right after
 * a reconnect (sent while the sidecar was down) — kept only when recent, so old history never turns into fresh requests.
 */
export function aceitarUpsert(type: string, message: WAMessage, agoraMs = Date.now()): boolean {
  if (type === "notify") return true;
  if (type !== "append") return false;
  const ms = timestampMs(message.messageTimestamp);
  return ms !== null && agoraMs - ms <= MAX_ATRASO_APPEND_MS;
}

export const IMAGE_TYPES = new Set(["image/jpeg", "image/png", "image/webp"]);
export const MAX_IMAGE_BYTES = 5 * 1024 * 1024;

// Decides whether a raw Baileys message should be forwarded to messaging-core, and extracts
// the minimal fields needed to do so. Kept as a pure function (no I/O) so it's unit-testable
// without a real Baileys socket. Deliberately conservative for this slice: only plain
// individual-chat text messages and photos (jpeg/png/webp, caption as text) are forwarded — no other media, no groups,
// no status updates — until there's an explicit decision to support them.
export function approvalCommand(text: string): boolean {
  return /^(?:APROVAR|REJEITAR)\s+[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i.test(text.trim());
}

export function selfApprovalReason(message: WAMessage, self?: { id: string; lid?: string }): string {
  if (!self) return "SELF_ID_MISSING";
  const phone = digitosDoJid(self.id);
  if (!phone) return "SELF_PHONE_UNKNOWN";
  const peer = message.key.remoteJid;
  if (!peer) return "PEER_MISSING";
  const sameLid = self.lid && peer.endsWith("@lid") &&
    peer.replace(/:\d+@lid$/, "@lid") === self.lid.replace(/:\d+@lid$/, "@lid");
  if (digitosDoJid(peer) !== phone && !sameLid) return "NOT_SELF_CHAT";
  const text = message.message?.conversation ?? message.message?.extendedTextMessage?.text;
  if (!text || !approvalCommand(text)) return "NOT_APPROVAL_COMMAND";
  return message.key.id ? "ACCEPTED" : "MESSAGE_ID_MISSING";
}

export function parseInboundMessage(message: WAMessage, self?: { id: string; lid?: string }): InboundEvent | null {
  if (message.key.fromMe) {
    if (selfApprovalReason(message, self) !== "ACCEPTED") return null;
    const command = message.message?.conversation ?? message.message?.extendedTextMessage?.text ?? "";
    return { externalMessageId: message.key.id!, from: digitosDoJid(self?.id)!, text: command.trim() };
  }

  const remoteJid = message.key.remoteJid;
  if (!remoteJid) return null;
  if (remoteJid === "status@broadcast") return null;
  if (remoteJid.endsWith("@g.us")) return null;

  const messageId = message.key.id;
  if (!messageId) return null;

  const img = message.message?.imageMessage;
  const text = message.message?.conversation ?? message.message?.extendedTextMessage?.text ?? img?.caption ?? "";
  const image = img && img.mimetype && IMAGE_TYPES.has(img.mimetype.split(";")[0].trim())
    ? { mimetype: img.mimetype.split(";")[0].trim(), fileLength: Number(img.fileLength ?? 0) }
    : undefined;
  if (!text && !image) return null;

  const event: InboundEvent = { externalMessageId: messageId, from: remetente(message.key as Record<string, unknown>, remoteJid), text };
  if (image) event.image = image;
  const ms = timestampMs(message.messageTimestamp);
  if (ms !== null) event.sentAt = new Date(ms).toISOString();
  return event;
}

// The sender as the same identifier consumers use to send: the phone number in digits (5541…), so the contact created
// by an inbound message is the same one an integration sends to. Accounts migrated to LIDs ("…@lid") carry the real
// number in remoteJidAlt (Baileys 7) or senderPn (Baileys 6); without it the LID stays as is.
export function remetente(key: Record<string, unknown>, remoteJid: string): string {
  const candidatos = [remoteJid, key.remoteJidAlt, key.senderPn].filter((v): v is string => typeof v === "string");
  for (const jid of candidatos) {
    const digitos = digitosDoJid(jid);
    if (digitos) return digitos;
  }
  return remoteJid;
}

// "5541999999999@s.whatsapp.net" (or with ":device") → "5541999999999"; anything else → null.
export function digitosDoJid(jid: string | null | undefined): string | null {
  if (!jid) return null;
  const m = /^(\d{8,15})(?::\d+)?@s\.whatsapp\.net$/.exec(jid);
  return m ? m[1] : null;
}

// Last resort for "…@lid" senders whose message carried no phone: ask Baileys' own LID→phone table (filled as the
// session meets contacts). Unknown LIDs stay as they are — the contact then shows up as "…@lid" in the panel.
export async function resolverLid(from: string, buscarPn: (lid: string) => Promise<string | null>): Promise<string> {
  if (!from.endsWith("@lid")) return from;
  try {
    return digitosDoJid(await buscarPn(from)) ?? from;
  } catch {
    return from;
  }
}

// Downloads the photo of an inbound message (at most MAX_IMAGE_BYTES). Too big or a failed download → no attachment,
// the caption still goes through. Logs only the channel/message ids — never the JID, caption or bytes.
export async function baixarImagem(parsed: InboundEvent, download: () => Promise<Buffer>, channelIdentityId: string): Promise<InboundAttachmentPayload[]> {
  if (!parsed.image) return [];
  if (parsed.image.fileLength > MAX_IMAGE_BYTES) {
    console.error(`inbound image [${channelIdentityId}/${parsed.externalMessageId}] skipped: larger than ${MAX_IMAGE_BYTES} bytes`);
    return [];
  }
  try {
    const bytes = await download();
    if (bytes.length === 0 || bytes.length > MAX_IMAGE_BYTES) return [];
    const ext = parsed.image.mimetype === "image/png" ? "png" : parsed.image.mimetype === "image/webp" ? "webp" : "jpg";
    return [{ filename: `whatsapp-${parsed.externalMessageId}.${ext}`.replace(/[^A-Za-z0-9._-]/g, "_"), contentType: parsed.image.mimetype,
      contentBase64: bytes.toString("base64") }];
  } catch (error) {
    console.error(`inbound image [${channelIdentityId}/${parsed.externalMessageId}] download failed:`, error instanceof Error ? error.message : "unknown error");
    return [];
  }
}
