// Push notifications to messaging-core's internal endpoint. Bounded retry (not infinite —
// see README's "Limites atuais"): a transient failure (core mid-restart, brief network blip)
// gets a few quick retries; a failure that persists past that is logged and the event is
// dropped rather than retried forever in memory. A durable outbox/Redis-backed retry queue
// (same pattern as the outbound message queue, etapa W6+) is the real fix and remains future
// work — this only narrows the window where a transient hiccup loses a message.
//
// Logging here is deliberately sanitized: never the internal token, never a JID, never
// message text — only channelIdentityId/externalMessageId (both safe correlation ids) and
// the HTTP outcome.

const CORE_BASE_URL = process.env.CORE_INTERNAL_BASE_URL ?? "";
const INTERNAL_TOKEN = process.env.SIDECAR_INTERNAL_TOKEN ?? "";
const MAX_ATTEMPTS = 3;
const RETRY_DELAY_MS = 500;

function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

/** Outcome of a delivery to the core: ok = 2xx; duplicate = the core already had this message (inbound only). */
export interface ResultadoCore { ok: boolean; duplicate: boolean }

async function lerDuplicado(response: Response): Promise<boolean> {
  try {
    const body = await response.json() as { duplicate?: unknown };
    return body?.duplicate === true;
  } catch {
    return false; // empty or non-JSON body: not a duplicate as far as we know
  }
}

async function postToCore(path: string, body: unknown, logId: string): Promise<ResultadoCore> {
  if (!CORE_BASE_URL) return { ok: false, duplicate: false };

  for (let attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
    try {
      const response = await fetch(`${CORE_BASE_URL}${path}`, {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "X-Internal-Token": INTERNAL_TOKEN,
        },
        body: JSON.stringify(body),
      });
      if (response.ok) return { ok: true, duplicate: await lerDuplicado(response) };
      console.error(`coreWebhook: ${path} [${logId}] attempt ${attempt}/${MAX_ATTEMPTS} returned HTTP ${response.status}`);
    } catch (error) {
      const reason = error instanceof Error ? error.message : "unknown error";
      console.error(`coreWebhook: ${path} [${logId}] attempt ${attempt}/${MAX_ATTEMPTS} failed to reach core: ${reason}`);
    }
    if (attempt < MAX_ATTEMPTS) {
      await sleep(RETRY_DELAY_MS * attempt);
    }
  }
  console.error(`coreWebhook: ${path} [${logId}] giving up after ${MAX_ATTEMPTS} attempts — event dropped`);
  return { ok: false, duplicate: false };
}

export async function onConnectionChange(channelIdentityId: string, status: "CONNECTED" | "DISCONNECTED", phoneNumber: string | null): Promise<void> {
  await postToCore("/internal/whatsapp/connection-events", { channelIdentityId, status, phoneNumber }, channelIdentityId);
}

export interface InboundAttachmentPayload { filename: string; contentType: string; contentBase64: string }

export function onInboundMessage(channelIdentityId: string,
                                 message: { externalMessageId: string; from: string; text: string; attachments?: InboundAttachmentPayload[]; sentAt?: string }): Promise<ResultadoCore> {
  return postToCore("/internal/whatsapp/inbound-messages", { channelIdentityId, ...message }, `${channelIdentityId}/${message.externalMessageId}`);
}
