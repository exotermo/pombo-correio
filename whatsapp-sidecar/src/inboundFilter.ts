import type { WAMessage } from "baileys";

export interface InboundEvent {
  externalMessageId: string;
  from: string;
  text: string;
}

// Decides whether a raw Baileys message should be forwarded to messaging-core, and extracts
// the minimal fields needed to do so. Kept as a pure function (no I/O) so it's unit-testable
// without a real Baileys socket. Deliberately conservative for this slice: only plain
// individual-chat text messages are forwarded — no media, no groups, no status updates —
// until there's an explicit decision to support them.
export function parseInboundMessage(message: WAMessage): InboundEvent | null {
  if (message.key.fromMe) return null;

  const remoteJid = message.key.remoteJid;
  if (!remoteJid) return null;
  if (remoteJid === "status@broadcast") return null;
  if (remoteJid.endsWith("@g.us")) return null;

  const messageId = message.key.id;
  if (!messageId) return null;

  const text = message.message?.conversation ?? message.message?.extendedTextMessage?.text;
  if (!text) return null;

  return { externalMessageId: messageId, from: remetente(message.key as Record<string, unknown>, remoteJid), text };
}

// The sender as the same identifier consumers use to send: the phone number in digits (5541…), so the contact created
// by an inbound message is the same one an integration sends to. Accounts migrated to LIDs ("…@lid") carry the real
// number in remoteJidAlt (Baileys 7) or senderPn (Baileys 6); without it the LID stays as is.
export function remetente(key: Record<string, unknown>, remoteJid: string): string {
  const candidatos = [remoteJid, key.remoteJidAlt, key.senderPn].filter((v): v is string => typeof v === "string");
  for (const jid of candidatos) {
    const m = /^(\d{8,15})(?::\d+)?@s\.whatsapp\.net$/.exec(jid);
    if (m) return m[1];
  }
  return remoteJid;
}
