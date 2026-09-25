/** Ready-to-copy client_credentials example. The secret is always a placeholder: the real one is only shown once at creation/rotation. */
export function oauthCurlExample(baseUrl: string, clientId: string): string {
  const base = baseUrl.replace(/\/+$/, "");
  return [
    `# 1) obtain an access token (valid 15 minutes)`,
    `TOKEN=$(curl -s -u "${clientId}:$CLIENT_SECRET" \\`,
    `  -d grant_type=client_credentials ${base}/oauth/token | jq -r .access_token)`,
    ``,
    `# 2) who am I?`,
    `curl -s -H "Authorization: Bearer $TOKEN" ${base}/api/v1/integrations/me`,
  ].join("\n");
}

/** Node/TypeScript webhook verification snippet for contract v2 (timestamp + "." + rawBody). */
export const WEBHOOK_VERIFY_SNIPPET = `import { createHmac, timingSafeEqual } from "node:crypto";

// rawBody must be the exact bytes received (do not re-serialise the JSON).
export function verifyWebhook(secret: string, headers: Record<string, string>, rawBody: string, seen: Set<string>) {
  const timestamp = headers["x-webhook-timestamp"];
  const signature = headers["x-signature"];
  if (!timestamp || !signature) return false;
  if (Math.abs(Date.now() / 1000 - Number(timestamp)) > 300) return false;          // replay window: 5 minutes
  const expected = "sha256=" + createHmac("sha256", secret).update(timestamp + "." + rawBody).digest("hex");
  const a = Buffer.from(expected), b = Buffer.from(signature);
  if (a.length !== b.length || !timingSafeEqual(a, b)) return false;
  const id = headers["x-webhook-id"];                                                // stable across retries
  if (seen.has(id)) return false;
  seen.add(id);
  return true;
}`;
