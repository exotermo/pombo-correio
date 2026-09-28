# Conectando um agente de IA (ou qualquer sistema externo)

Este guia cobre o ciclo completo: **criar a integração → obter token → ler `/integrations/me` → registrar o webhook → validar a
assinatura → receber a mensagem → responder pela API → acompanhar no dashboard e na auditoria**. Tudo é isolado por tenant: o
`tenant_id` e o `integration_id` vêm sempre do JWT, nunca do corpo, da query ou do path.

```
cliente → canal (WhatsApp/Telegram/…) → messaging-core
   → evento persistido (domain_events) → entrega assinada (fila Postgres, retry/dead-letter)
   → o agente valida assinatura → processa → POST /api/v1/messages (Idempotency-Key = eventId)
   → auditoria (integration_id + request_id) → dashboard
```

## 1. Criar a integração (humano OWNER/ADMIN)

No dashboard: **Integrações → Nova integração → “Usar preset de agente de IA”**, ou por API com um token de dashboard:

```bash
curl -s -X POST "$CORE/api/v1/integrations" \
  -H "Authorization: Bearer $DASHBOARD_TOKEN" -H 'Content-Type: application/json' \
  -d '{"slug":"meu-agente","name":"Meu Agente","integrationType":"AI_AGENT","preset":"AI_AGENT"}'
```

A resposta traz `clientId` e **`clientSecret` uma única vez** (só o hash BCrypt fica no banco). Guarde num cofre de segredos.

Scopes do preset `AI_AGENT`: `messages:read messages:send messages:receive callbacks:receive tasks:create tasks:execute`.
Integrações do tipo `AI_AGENT` **não podem** receber `channels:manage` nem `audit:read` (o servidor responde 422 `invalid_scope`), e
`printers:manage` / `dashboard:admin` nem existem na allowlist.

## 2. Obter token (client_credentials)

```bash
TOKEN=$(curl -s -u "$CLIENT_ID:$CLIENT_SECRET" -d grant_type=client_credentials "$CORE/oauth/token" | jq -r .access_token)
```

O token dura 15 minutos e carrega `token_use=integration`, `integration_id`, `tenant_id` e `scope`. Integração **desativada ou
revogada não consegue emitir token** (401 — a resposta é idêntica à de credencial inválida, sem enumeração). Renove o token
antes de expirar; não há refresh token.

## 3. Quem sou eu / heartbeat

```bash
curl -s -H "Authorization: Bearer $TOKEN" "$CORE/api/v1/integrations/me"          # status, scopes, lastSeenAt
curl -s -X POST -H "Authorization: Bearer $TOKEN" "$CORE/api/v1/integrations/heartbeat"  # a cada 1–5 min
```

O heartbeat atualiza `lastSeenAt`; o dashboard sinaliza integrações sem heartbeat há mais de 10 minutos em **Saúde da operação**.

## 4. Registrar o webhook (humano com `callbacks:manage`)

```bash
curl -s -X POST "$CORE/api/v1/callbacks" -H "Authorization: Bearer $DASHBOARD_TOKEN" -H 'Content-Type: application/json' \
  -d '{"url":"https://meu-agente.example.com/webhooks/messager","integrationId":"<uuid da integração>","description":"Agent inbox","contractVersion":2}'
```

Devolve `secret` (`whsec_…`) **uma vez**. Um webhook vinculado a uma integração só recebe eventos enquanto ela estiver `ACTIVE` e tiver
`messages:receive` **e** `callbacks:receive`. Só entram na fila mensagens de contatos **permitidos** (`allowed`) com o grant
`AUTOMATION_INBOUND`. URLs `http(s)` sem credenciais embutidas; endereços link-local/metadata (ex.: `169.254.169.254`) são recusados e
redirects nunca são seguidos. Em produção defina `MESSAGING_WEBHOOK_REQUIRE_HTTPS=true`.

## 5. Formato do evento (contrato v2)

```json
{
  "eventId": "8f0d…",              "eventType": "MESSAGE_RECEIVED",
  "tenantId": "…",                 "integrationId": "…",       "requestId": "…",
  "channel":  { "id": "…", "type": "WHATSAPP" },
  "contact":  { "id": "…", "externalId": "5511999999999" },
  "message":  { "id": "…", "text": "Preciso de ajuda", "receivedAt": "2026-09-24T19:00:00Z" }
}
```

Cabeçalhos: `X-Request-Id`, `X-Webhook-Id` (**estável entre retries** — use para deduplicar), `X-Webhook-Timestamp` (epoch s),
`X-Webhook-Attempt` (1, 2, …), `X-Webhook-Event` e `X-Signature: sha256=<hex>`.

Assinatura: `HMAC_SHA256(secret, X-Webhook-Timestamp + "." + corpo_bruto)`. **Use o corpo exatamente como recebido** (não reserialize).
Webhooks legados (`contractVersion: 1`, criados antes desta versão) continuam assinando só o corpo e enviando `inbound_message`; migre com
`PATCH /api/v1/callbacks/{id} {"contractVersion":2}` (sem volta).

### Validação em TypeScript (Node 20+)

```ts
import { createHmac, timingSafeEqual } from "node:crypto";
import express from "express";

const SECRET = process.env.MESSAGER_WEBHOOK_SECRET!;
const seen = new Map<string, number>();                       // use Redis/DB em produção
const app = express();

app.post("/webhooks/messager", express.raw({ type: "application/json" }), (req, res) => {
  const body = req.body.toString("utf8");                     // corpo bruto
  const ts = req.header("x-webhook-timestamp") ?? "";
  const sig = req.header("x-signature") ?? "";
  const id = req.header("x-webhook-id") ?? "";
  if (Math.abs(Date.now() / 1000 - Number(ts)) > 300) return res.sendStatus(400);         // janela anti-replay
  const expected = "sha256=" + createHmac("sha256", SECRET).update(`${ts}.${body}`).digest("hex");
  const a = Buffer.from(expected), b = Buffer.from(sig);
  if (a.length !== b.length || !timingSafeEqual(a, b)) return res.sendStatus(401);
  if (seen.has(id)) return res.sendStatus(200);                                          // retry já processado: confirme e ignore
  seen.set(id, Date.now());

  res.sendStatus(202);                                        // responda RÁPIDO (timeout de 10 s); processe em fila própria
  void handle(JSON.parse(body));
});

async function handle(event: any) {
  if (event.eventType !== "MESSAGE_RECEIVED") return;
  const reply = await fetch(`${process.env.CORE}/api/v1/messages`, {
    method: "POST",
    headers: { authorization: `Bearer ${await token()}`, "content-type": "application/json", "idempotency-key": event.eventId },
    body: JSON.stringify({ channelIdentityId: event.channel.id, to: event.contact.externalId, text: "Claro! Como posso ajudar?" }),
  });
  if (!reply.ok) console.error("reply failed", reply.status, reply.headers.get("x-request-id"));   // logue o request id, nunca o token
}
```

Regras de retry: qualquer `2xx` confirma. Outro status, timeout (10 s) ou erro de rede gera nova tentativa com backoff exponencial
(30 s → 2 min → 8 min → 32 min → ~2 h; máx. 6 tentativas — `MESSAGING_WEBHOOK_*`). Esgotadas, a entrega vira **dead-letter** (visível em
*Falhas e retries*) e, após 10 falhas consecutivas, o webhook é **pausado automaticamente**. Depois de corrigir o destino:
*Retomar* + *Reenviar falhas* (ou `POST /callbacks/{id}/resume` e `/retry`). Trate o handler como **idempotente**: o mesmo `X-Webhook-Id`
pode chegar mais de uma vez.

## 6. Ler mensagens e responder

```bash
curl -s -H "Authorization: Bearer $TOKEN" "$CORE/api/v1/messages/inbound?size=25&since=2026-09-24T00:00:00Z"   # messages:read

curl -s -X POST "$CORE/api/v1/messages" -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -H "Idempotency-Key: $EVENT_ID" \
  -d '{"channelIdentityId":"<channel.id>","to":"5511999999999","text":"Olá!"}'                                   # messages:send
```

- `Idempotency-Key`: mesma chave + mesmo texto devolve a mensagem original (`Idempotency-Replayed: true`); mesma chave com texto diferente → 422
  `idempotency_key_reuse`. A chave é **por tenant**.
- Integrações só podem responder a contatos **já conhecidos e permitidos** (`422 contact_not_allowed` caso contrário).
- O envio é assíncrono (202). Consulte `GET /api/v1/messages/{id}` para `QUEUED → SENT/FAILED`.
- Limites: `429` com `Retry-After` (≤ 30 s): por integração, tenant, canal (120/min), endpoint. Faça backoff.

## 7. Acompanhar

| Onde | O quê |
| --- | --- |
| Dashboard → Integrações | status, scopes, última atividade, falhas, eventos, testar callback |
| Dashboard → Eventos de webhook / Falhas e retries | cada entrega, tentativas (HTTP, duração), reenvio |
| Dashboard → Rastreabilidade | `MESSAGE_SEND_REQUESTED`, `INTEGRATION_TOKEN_ISSUED`, … filtráveis por integração e `X-Request-Id` |
| `GET /api/v1/integrations/{id}/events` | heartbeats, tokens emitidos/negados, rotações |

## 8. Operação segura

- **Rotacionar**: `POST /api/v1/integrations/{id}/rotate-secret` (o antigo para de valer na hora; tokens já emitidos vivem até 15 min).
- **Revogar**: `POST /api/v1/integrations/{id}/disable` (reversível) ou `/revoke` (definitivo, destrói a credencial).
- Nunca logue `client_secret`, `access_token`, `secret` do webhook nem o texto completo das mensagens; logue `X-Request-Id`.
