# messager-interface

Gateway de mensageria genérico e multi-tenant: cadastre contas WhatsApp, bots Telegram/Discord,
email e SMS Twilio e envie/receba mensagens por uma API única, sem se
preocupar com os detalhes de cada canal.

## Arquitetura

```text
                         ┌─────────────────────────────┐
Cliente (Bearer JWT) ───▶│  messaging-core (Java 21)    │
                         │  Spring Boot, OAuth2 Res.Srv │
                         │  Postgres + Redis            │
                         └───────────┬──────────────────┘
                                     │ HTTP interno, rede isolada
                                     ▼
                         ┌─────────────────────────────┐
                         │  whatsapp-sidecar (Node 20+) │
                         │  Baileys, uma sessão por      │
                         │  número/tenant                │
                         └─────────────────────────────┘
```

`messaging-core` é o único serviço publicado; `whatsapp-sidecar` fica só na rede interna, nunca
exposto — ele só entende Baileys/WhatsApp, o núcleo trata isso como um adapter de canal entre
outros.

## Como rodar do zero

```bash
cp .env.example .env
# preencha POSTGRES_PASSWORD, MESSAGING_JWT_SECRET, MESSAGING_ADMIN_TOKEN e
# SIDECAR_INTERNAL_TOKEN com valores aleatórios de ao menos 32 bytes cada.
# Para todos os canais com credenciais, gere uma chave AES aleatória: openssl rand -base64 32
# e coloque o resultado em MESSAGING_CHANNEL_CREDENTIAL_KEY no .env.
# Para o login humano, gere MESSAGING_DASHBOARD_MFA_KEY do mesmo modo.
# O .env.example aponta o SMTP local para Mailpit (UI em http://127.0.0.1:8025).
docker compose up -d --build
curl http://127.0.0.1:8090/actuator/health
```

## OpenAPI / Swagger

Com a stack em execução, a UI está em `http://127.0.0.1:8090/swagger-ui.html` e o JSON em
`http://127.0.0.1:8090/v3/api-docs`. Esses paths são públicos para facilitar desenvolvimento;
a execução dos endpoints `/api/v1/**` continua protegida, exceto o bootstrap administrativo e
`/oauth/token`, como o contrato indica.

Para testar pela UI, crie um tenant, obtenha o token e use **Authorize** com `Bearer $TOKEN`:

```bash
TOKEN=$(curl -s -u "$CLIENT_ID:$CLIENT_SECRET" -d grant_type=client_credentials \
  http://127.0.0.1:8090/oauth/token | jq -r .access_token)
```

Depois execute, por exemplo, `GET /api/v1/channels`. O contrato documenta os erros
`{code,message}` produzidos pelo `ApiExceptionHandler`.

As rotas novas documentadas são `POST/GET/PATCH/DELETE /api/v1/groups`,
`GET/POST /api/v1/groups/{id}/members`, `DELETE /api/v1/groups/{id}/members/{contactId}`,
`GET/PUT /api/v1/contacts/{contactId}/scopes` e o novo corpo de `POST /api/v1/channels`.
Também estão documentados `POST /webhooks/twilio/{channelId}` e
`GET/POST /api/v1/printers`, `GET/DELETE /api/v1/printers/{id}` e
`POST /api/v1/printers/{id}/test-print`, além de `POST /api/v1/channels/{channelId}/cancel`
e `GET /api/v1/audit-events`. Integrações externas usam `POST/GET /api/v1/integrations`,
`GET /api/v1/integrations/{id}`, `GET /api/v1/integrations/me`, os endpoints de ativação e
`POST /api/v1/integrations/{id}/rotate-secret`; cada integração recebe scopes próprios e um
client secret mostrado uma única vez.

## Rastreabilidade e cancelamento de canais

O cancelamento de um canal é lógico e irreversível: `POST /api/v1/channels/{channelId}/cancel`
muda o status para `CANCELED`, impede que eventos tardios do adapter reativem o pareamento e
preserva a identidade, credenciais cifradas, mensagens e histórico. A ação, assim como a criação
do canal, é gravada na tabela append-only `audit_events`. A tela **Rastreabilidade** do dashboard
consulta `GET /api/v1/audit-events` e mostra esses eventos isolados por tenant. Nenhuma ação de
cancelamento remove dados operacionais.

## Login humano do dashboard

O login do navegador usa email, senha e TOTP (Google Authenticator ou app compatível). Ele é
separado do `client_credentials` de integrações, que continua funcionando sem alterações.
Senhas ficam como hash BCrypt com salt individual; o segredo TOTP é cifrado com AES-256-GCM
usando `MESSAGING_DASHBOARD_MFA_KEY` (32 bytes aleatórios em Base64). Guarde essa chave fora do
banco e em backup seguro: perdê-la impede verificar os TOTP existentes. Tokens de convite,
recuperação, desafio e refresh são aleatórios e só seus hashes SHA-256 ficam no banco.

Para começar em ambiente local, configure as variáveis do `.env.example` e suba o core. O
Mailpit recebe convites e links de recuperação sem enviar email externo. Crie um tenant pela
rota administrativa existente e copie o `id` retornado. Então envie o convite inicial:

```bash
curl -i -X POST http://127.0.0.1:8090/api/v1/admin/dashboard-invitations \
  -H "X-Admin-Token: $MESSAGING_ADMIN_TOKEN" -H 'Content-Type: application/json' \
  -d '{"tenantId":"UUID_DO_TENANT","email":"admin@example.com"}'
```

Abra o link em `http://127.0.0.1:8025`, defina uma senha de 12–64 caracteres e cadastre o
TOTP lendo o QR exibido no dashboard. Oito códigos de recuperação são mostrados uma única
vez; salve-os antes de entrar. O primeiro usuário de um tenant recebe o papel `OWNER`. Papéis:
`OWNER`, `ADMIN`, `OPERATOR`, `VIEWER`, `BILLING` (ver *Usuários, papéis e sessões* abaixo). Usuários
são convidados por `POST /api/v1/dashboard-users/invite` com `{email,role}` (o antigo
`POST /api/v1/dashboard-auth/invitations` continua funcionando). O primeiro convite requer
`X-Admin-Token`; não há cadastro público. Cada email pertence a um único tenant neste modelo.

Rotas humanas documentadas no Swagger: `POST /api/v1/dashboard-auth/login`, `/activate`,
`/mfa/setup`, `/mfa/confirm`, `/mfa/verify`, `/password-reset/request`,
`/password-reset/confirm`, `/refresh`, `/logout`, `/invitations` e
`GET /api/v1/dashboard-auth/me`. A senha nunca produz um access token antes do TOTP.
O access token dura 15 minutos e fica só na memória da SPA; o refresh token dura sete dias,
é rotacionado e vai em cookie HttpOnly. Reutilizar token de refresh já consumido falha.
Recuperação de senha revoga todas as sessões, mas mantém o TOTP obrigatório.

Em produção, use HTTPS, SMTP real e `MESSAGING_DASHBOARD_SECURE_COOKIE=true`; configure
`MESSAGING_DASHBOARD_PUBLIC_URL` e CORS para a origem exata do dashboard. Proteja os secrets
do SMTP, JWT e MFA no gerenciador de secrets do deploy. O Mailpit do compose é apenas para
desenvolvimento e não deve ser exposto em produção. Access tokens de dashboard são atrelados a
uma **sessão no servidor**: logout, logout global, reset de senha, desativação do usuário,
troca de papel ou revogação por um administrador os invalidam em poucos segundos (cache de 5 s
por instância).

## Canais suportados e credenciais

| Canal | Registro e transporte | Estado |
| --- | --- | --- |
| WhatsApp | QR via sidecar Baileys; inbound por webhook interno; outbound pelo sidecar | Existente, reconexão de sessão |
| Telegram | `POST /api/v1/channels` com `{"channelType":"TELEGRAM","botToken":"<token do BotFather>"}`; inbound por polling `getUpdates` a cada 3s; outbound por `sendMessage` | Texto em chats privados; token validado via `getMe` na criação |
| Discord | Bot JDA com Gateway persistente; inbound de um canal de texto de guild e outbound para esse mesmo canal | Requer intent privilegiado `MESSAGE_CONTENT` habilitado |
| Email | IMAP UID polling a cada 10s, SMTP por conta; texto simples | Entradas são persistidas sem callbacks automáticos: `From` é falsificável |
| SMS | Twilio REST para envio; webhook HTTP assinado para recebimento | Requer endpoint público HTTPS e número Twilio; cada SMS pode gerar cobrança |

Para canais com credenciais, configure `MESSAGING_CHANNEL_CREDENTIAL_KEY` com 32 bytes aleatórios em Base64
(`openssl rand -base64 32`). O core precisa de saída HTTPS para `api.telegram.org`. O token
não é retornado em GET/listagem. Em um deploy WhatsApp-only, a chave pode ficar vazia; uma
tentativa de registrar Telegram, Discord, email ou SMS falhará até configurá-la.

`POST /api/v1/channels` recebe `config` para Discord, email e SMS. Exemplos (substitua os
valores; nunca registre esses corpos em logs):

```json
{"channelType":"DISCORD","config":{"botToken":"...","guildId":"123456789012345678","channelId":"223456789012345678"}}
{"channelType":"EMAIL","config":{"address":"bot@example.com","smtpHost":"smtp.example.com","smtpPort":"587","smtpUser":"bot","smtpPassword":"...","smtpSecurity":"STARTTLS","imapHost":"imap.example.com","imapPort":"993","imapUser":"bot","imapPassword":"...","imapSecurity":"SSL"}}
{"channelType":"SMS","config":{"accountSid":"AC...","authToken":"...","fromNumber":"+15551234567"}}
```

Discord valida acesso do bot ao servidor/canal durante o cadastro. O destino de
`POST /api/v1/messages` é o `channelId` cadastrado (não um usuário arbitrário); texto limitado
a 2.000 caracteres. Destino diferente é rejeitado antes de enfileirar. Uma instância do core
mantém a conexão Gateway e a reabre após restart.
Inbound identifica o autor como contato; outbound publica no canal configurado, portanto não
é uma resposta privada ao autor nem compartilha a mesma conversa por contato.
Bots com centenas de servidores ou múltiplas réplicas requerem sharding/coordenação futura.

Email valida IMAP e SMTP no cadastro e inicia o cursor no UID atual: não importa emails
históricos. A entrada preserva UIDVALIDITY+UID como ID idempotente e suporta partes
`text/plain` de MIME; HTML puro e anexos são ignorados. Por segurança, o cabeçalho `From`
**não** é considerado identidade autenticada: email inbound não dispara callbacks/automação
mesmo se o contato estiver liberado. SMTP e IMAP sem TLS são recusados por padrão; para
testes locais apenas, `MESSAGING_EMAIL_ALLOW_PLAINTEXT=true` habilita o valor `NONE` na conta.
O operador também deve preencher `MESSAGING_EMAIL_ALLOWED_HOSTS` com os hosts SMTP e IMAP
autorizados (separados por vírgula); vazio bloqueia novos cadastros de email.

SMS exige `MESSAGING_SMS_PUBLIC_BASE_URL=https://seu-dominio` no core. A resposta de cadastro
traz `webhookUrl`; configure essa URL como webhook de mensagem recebida no número Twilio.
O cadastro consulta a API da Twilio e recusa um número que não pertence à conta informada
(`400 sms_sender_not_owned`, sem gravar o canal).
`X-Twilio-Signature`, Account SID e número destinatário são validados antes de persistir.
O destinatário de outbound deve estar em E.164. Além do limite por conversa, há limite
best-effort por canal/hora (`MESSAGING_SMS_OUTBOUND_PER_HOUR`, padrão 100). Configure teto de
gastos também na conta Twilio. Não use a URL `localhost` para webhook público.

Escolha de persistência: tabela separada `channel_credentials`, coluna `config_encrypted BYTEA`
com AES-256-GCM, nonce aleatório por escrita. Preferimos a tabela separada à coluna no
`channel_identities` para impedir que consultas/listagens comuns carreguem segredos. A chave
fica fora do banco, em variável de ambiente; faça backup seguro dela, pois perdê-la torna os
tokens irrecuperáveis. `external_ref` guarda apenas o identificador não secreto da conta. A chave
deve ser entregue pelo gerenciador de secrets do deploy em produção; `.env` é só para uso local.
Ao iniciar, o core verifica todas as credenciais persistidas e falha no boot se a chave estiver
ausente ou incorreta; assim não anuncia canais `CONNECTED` incapazes de operar.

Autorização por permissão (ver `docs/SECURITY.md`): `channels:manage` cadastra canais (e, por
legado, altera contatos/grupos), `messages:send` enfileira mensagens, `callbacks:manage` gerencia
webhooks, `printers:manage` gerencia impressoras. Leituras exigem a permissão `*:read`
correspondente (`X:manage` implica `X:read`); tokens **técnicos** (client_credentials do tenant,
scopes fixos `messages:send channels:manage callbacks:manage`) mantêm leitura implícita para
não quebrar clientes existentes, enquanto tokens de **integração** só fazem o que seus scopes
permitem. Escritas sem mapeamento explícito são negadas por padrão. Usuários do dashboard seguem
o papel (`OWNER/ADMIN` tudo; `OPERATOR` mensagens/contatos/grupos; `VIEWER` leitura + auditoria).

## Impressoras de rede

Impressoras são recursos próprios, não `ChannelType`: não têm contato, conversa nem inbound.
Configure `MESSAGING_PRINTER_ALLOWED_HOSTS` com nomes/IPs aprovados pelo operador, separados
por vírgula; vazio impede novos cadastros. A tela Impressoras (ou `POST /api/v1/printers`
com `{name,ippUri}`) consulta capacidades via IPP/2.0 e só cadastra o dispositivo se ele
anunciar `application/pdf`. `GET /api/v1/printers` lista destinos do tenant;
`POST /api/v1/printers/{id}/test-print` envia uma página PDF fixa;
`DELETE /api/v1/printers/{id}` remove só o cadastro. `ipp://` e `ipps://` são aceitos
(porta padrão 631);
prefira IPPS em redes não confiáveis. Não há acesso TCP/9100 nem URL livre fora da allowlist.
IPP Everywhere não obriga suporte a PDF; impressoras só PWG Raster ainda não são suportadas.
O teste confirma aceitação do job pelo IPP, não conclusão física; não há spool durável.
Cadastro, exclusão e página de teste exigem `printers:manage` (dashboard `OWNER/ADMIN`); tokens técnicos
atuais não recebem esse scope e, portanto, não podem imprimir por padrão. As três ações são auditadas.

## Grupos e permissões

Grupos são listas de contatos do tenant, com `POST/GET/PATCH/DELETE /api/v1/groups` e
`GET/POST /api/v1/groups/{id}/members`, `DELETE /api/v1/groups/{id}/members/{contactId}`.
Um contato pode estar em vários grupos. Grupos são organizacionais: **não concedem scopes**.
O conjunto explícito por contato é lido/substituído em
`GET/PUT /api/v1/contacts/{contactId}/scopes`, por exemplo
`{"scopes":["AUTOMATION_INBOUND","AUTOMATION_OUTBOUND","BROADCAST"]}`.

Regra de precedência: `allowed=false` bloqueia callback inbound independentemente dos scopes;
com `allowed=true`, callback inbound requer `AUTOMATION_INBOUND`. Novos contatos começam
bloqueados e sem scopes. Na migração V4, contatos previamente `allowed=true` recebem
`AUTOMATION_INBOUND` para preservar o comportamento anterior. A rota `/allow` concede esse
scope se faltante; `/block` preserva scopes configurados, mas suspende seu efeito inbound.
`AUTOMATION_OUTBOUND` e `BROADCAST` são grants armazenados para integração futura com clientes
de serviço; **a rota atual `/api/v1/messages` ainda não os aplica**, para preservar o contrato
outbound existente. Não trate esses dois grants como enforcement ativo.

## Pareamento de um número WhatsApp (validado ao vivo)

1. Crie um tenant (guarde `clientId`/`clientSecret` — o secret só é mostrado uma vez):

   ```bash
   curl -X POST http://127.0.0.1:8090/api/v1/admin/tenants \
     -H "X-Admin-Token: $MESSAGING_ADMIN_TOKEN" -H "Content-Type: application/json" \
     -d '{"name":"Meu tenant"}'
   ```

2. Rode `connect-whatsapp.sh` com as credenciais do tenant:

   ```bash
   CLIENT_ID=... CLIENT_SECRET=... ./connect-whatsapp.sh
   ```

   O script cria um `ChannelIdentity` WhatsApp via `POST /api/v1/channels`, salva o QR mais
   recente em `whatsapp-qr.png` e faz polling em `GET /api/v1/channels/{id}` até o status virar
   `CONNECTED`. Escaneie o QR pelo WhatsApp do celular (Configurações → Aparelhos conectados →
   Conectar um aparelho).

3. Uma vez `CONNECTED`, a sessão fica persistida em `/app/sessions/{channelIdentityId}`
   (volume `whatsapp_sessions`) — um restart do `whatsapp-sidecar` reconecta sozinho, sem novo
   QR, desde que o container reinicie e `POST /sessions/{id}/start` seja chamado de novo para
   aquele id (o núcleo faz isso automaticamente ao reiniciar; via sidecar direto, é só repetir
   a chamada interna).

Esse fluxo foi validado de ponta a ponta em 2026-09-22, incluindo reconexão após restart do
container sem novo QR.

## Webhook interno de mensagens recebidas

`whatsapp-sidecar` encaminha cada mensagem de texto individual recebida para
`POST /internal/whatsapp/inbound-messages` em `messaging-core` (nunca exposto publicamente,
exige `X-Internal-Token`):

```json
{"channelIdentityId":"UUID","externalMessageId":"string","from":"string","text":"string"}
```

Resposta `202 Accepted` com `{"duplicate": false}` na primeira entrega, `{"duplicate": true}`
em qualquer redelivery do mesmo `externalMessageId` — nunca cria Contact/Conversation/
InboundMessage duplicados, mesmo sob concorrência (duas entregas simultâneas do mesmo evento).

`messaging-core` resolve/cria `Contact` e `Conversation` automaticamente a partir do remetente
e persiste a `InboundMessage`. **Nesta etapa, isso é só persistência — nenhuma mensagem
recebida aciona LLM, ferramenta ou qualquer automação.** Essa integração é um slice futuro.

### Limites atuais

- Só mensagens de texto simples (`conversation`/`extendedTextMessage.text`) — sem mídia.
- Mensagens de grupo (`@g.us`) e de status (`status@broadcast`) são ignoradas de propósito.
- Mensagens enviadas por você mesmo (`fromMe`) são ignoradas, com uma exceção: no canal de
  `WHATSAPP_SELF_APPROVAL_CHANNEL_ID`, os comandos `APROVAR`/`REJEITAR <uuid>` do chat próprio são aceitos e
  respondidos ("Pombo recebeu…"), e `POMBO TESTE` responde "Pombo ouvindo". Sem resposta = o aparelho vinculado parou
  de receber: use **Reparear (mesmo canal)** no painel. Ver [docs/integrations/whatsapp-chat-proprio.md](docs/integrations/whatsapp-chat-proprio.md).
- Retry limitado no sidecar (3 tentativas, backoff linear ~0.5s/1s) para cada chamada ao
  `messaging-core` — cobre falhas transitórias (restart do core, blip de rede), não uma fila
  durável. Se as 3 tentativas falharem, o evento é logado (sanitizado) e descartado.

## Envio de mensagens (outbound)

```bash
curl -X POST http://127.0.0.1:8090/api/v1/messages \
  -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"channelIdentityId":"UUID","to":"5511999999999","text":"oi"}'
```

Assíncrono — `202 Accepted` imediato com `{"id","status":"QUEUED","externalMessageId":null}`; a
entrega real acontece depois, via `OutboundWorker` (poll no Postgres a cada 2s, mesmo padrão
Postgres+claim atômico+retry/backoff+recuperação de órfãos, mesmo desenho usado por outros serviços do ecossistema —
mas **sem Redis nesta etapa**: o polling sozinho já é um mecanismo completo e correto, Redis só
adicionaria latência menor, não corretude). Consulte o resultado em
`GET /api/v1/messages/{id}` (`QUEUED → SENT`, com `externalMessageId` preenchido, ou `FAILED`
depois de esgotar `max_attempts`).

## Callbacks / webhooks

Gerencie webhooks pelo dashboard (**Webhooks**, **Eventos de webhook**, **Falhas e retries**) ou pela API
(`/api/v1/callbacks`: `POST`, `GET`, `GET/{id}`, `PATCH/{id}`, `POST/{id}/test|retry|pause|resume|rotate-secret`,
`GET/{id}/deliveries`, `GET /deliveries`, `GET /deliveries/{id}/attempts`).

```bash
curl -X POST http://127.0.0.1:8090/api/v1/callbacks \
  -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"url":"https://seu-sistema/webhook","description":"Meu agente","contractVersion":2}'
```

Devolve `secret` (`whsec_…`) **uma única vez**; no banco fica cifrado (AES-GCM, `MESSAGING_CHANNEL_CREDENTIAL_KEY`).
Cada `InboundMessage` nova (nunca uma redelivery) de um contato permitido gera primeiro um **evento persistido**
(`domain_events`) e depois uma entrega por subscription elegível, processada pelo `CallbackWorker` (fila Postgres) — nunca HTTP
síncrono no fluxo da mensagem.

| | `contractVersion: 1` (legado, padrão em `POST` sem o campo e nos webhooks existentes) | `contractVersion: 2` (recomendado) |
| --- | --- | --- |
| Assinatura | `X-Signature: sha256=HMAC(secret, corpo)` | `X-Signature: sha256=HMAC(secret, timestamp + "." + corpo)` |
| Evento | `inbound_message` (campos `channelIdentityId`, `from`, `text`, …) | `MESSAGE_RECEIVED` com `eventId, tenantId, integrationId, requestId, channel, contact, message` |
| Cabeçalhos extras | `X-Request-Id`, `X-Webhook-Id/Timestamp/Attempt/Event` | idem |

Recebimento: valide a assinatura sobre o **corpo bruto**, rejeite timestamps > 5 min, deduplique por `X-Webhook-Id` e responda `2xx` rápido. Qualquer outra
resposta, timeout (10 s) ou erro de rede gera retry **exponencial** (30 s, 2 min, 8 min, 32 min, ~2 h; 6 tentativas), depois **dead-letter**; 10 falhas consecutivas **pausam** o
webhook. `POST /callbacks/{id}/test` enfileira um `WEBHOOK_TEST`; `POST /callbacks/{id}/retry` reenvia dead-letters; histórico de tentativas em
`/callbacks/deliveries/{id}/attempts`. Destinos link-local/metadata são recusados e redirects não são seguidos. Exemplo completo em `docs/integrations/ai-agent.md`.

Payload legado (v1):

```json
{"eventType":"inbound_message","channelIdentityId":"UUID","conversationId":"UUID","messageId":"UUID","externalMessageId":"string","from":"string","text":"string","receivedAt":"ISO-8601"}
```

### Limitações conhecidas (outbound/callback)

- Sem Redis Streams para despacho de baixa latência — só polling Postgres a cada 2s (latência
  máxima de envio/entrega: ~2s, não instantâneo).
- Se um canal desconectar depois do `202` de enfileiramento, o worker não chama o adapter;
  tenta novamente com backoff e marca a mensagem como falha ao esgotar as tentativas.
- Inserção da `InboundMessage` e o enfileiramento das entregas de callback não estão na mesma
  transação — em tese, um crash exatamente entre as duas operações deixaria a mensagem
  persistida sem callback enfileirado. Não observado nos testes, mas é uma lacuna conhecida.
- Webhooks pausados acumulam entregas na fila (sem teto); retome ou reenvie.

## Anti-spam e allowlist (W8)

Todo `Contact` novo entra com `allowed=false`: a mensagem inbound é sempre persistida
(auditoria), mas **não dispara callback** até o tenant liberar aquele contato explicitamente.
Isso evita que qualquer número desconhecido já acione automação (LLM, etc.) sem controle.

```bash
# listar contatos do tenant
curl http://127.0.0.1:8090/api/v1/contacts -H "Authorization: Bearer $TOKEN"

# liberar/bloquear um contato
curl -X POST http://127.0.0.1:8090/api/v1/contacts/$CONTACT_ID/allow -H "Authorization: Bearer $TOKEN"
curl -X POST http://127.0.0.1:8090/api/v1/contacts/$CONTACT_ID/block -H "Authorization: Bearer $TOKEN"
```

Também há rate limit de outbound por conversa (`messaging.rate-limit.outbound-per-minute`,
default 20/min) — excedido, `POST /api/v1/messages` responde `429 rate_limit_exceeded` (com `Retry-After`).
Os demais limites (IP, tenant, integração, `client_id`, endpoint, canal) estão em *Rate limiting*.

Listagem de canais do tenant (usada pelo dashboard):

```bash
curl http://127.0.0.1:8090/api/v1/channels -H "Authorization: Bearer $TOKEN"
```

## Operação SaaS (multi-tenant)

Documentos: `docs/SAAS_BASELINE.md` (estado inicial e plano), `docs/SECURITY.md`, `docs/OBSERVABILITY.md`, `docs/BACKUP_POLICY.md`, `docs/DISASTER_RECOVERY.md`, `docs/API_VERSIONING.md`,
`docs/RELEASE.md`, `docs/integrations/ai-agent.md`, `CHANGELOG.md`. **Billing, planos, trial, Stripe/Mercado Pago e cobrança estão fora de escopo.**

### Como rodar

```bash
cp .env.example .env            # preencha os segredos (openssl rand -base64 32 / -hex 32)
docker compose up -d --build    # postgres, redis, mailpit (dev), sidecar e core (Flyway migra sozinho)
curl http://127.0.0.1:8090/actuator/health/readiness
```
Testes: `mvn -f messaging-core verify` (JDK 21; Testcontainers sobe Postgres/Redis reais — exige Docker). Smoke do compose: `./scripts/smoke-test.sh`.
Backup/restore: `./scripts/test-backup-restore.sh`. Swagger: `http://127.0.0.1:8090/swagger-ui.html` (contrato validado em CI).

### Criar tenant, usuário, integração e token

```bash
# 1) tenant (bootstrap; X-Admin-Token) — guarda clientId/clientSecret técnicos (mostrados uma vez)
curl -X POST $CORE/api/v1/admin/tenants -H "X-Admin-Token: $MESSAGING_ADMIN_TOKEN" -H 'Content-Type: application/json' -d '{"name":"Acme"}'
# 2) primeiro usuário (vira OWNER): convite por e-mail → ativar → senha + TOTP  (ver "Login humano do dashboard")
curl -X POST $CORE/api/v1/admin/dashboard-invitations -H "X-Admin-Token: $MESSAGING_ADMIN_TOKEN" -H 'Content-Type: application/json' -d '{"tenantId":"<id>","email":"owner@acme.com"}'
# 3) demais usuários (OWNER/ADMIN, token humano):  POST /api/v1/dashboard-users/invite {"email","role"}
# 4) integração (humano OWNER/ADMIN):
curl -X POST $CORE/api/v1/integrations -H "Authorization: Bearer $HUMAN" -H 'Content-Type: application/json' \
  -d '{"slug":"meu-agente","name":"Meu Agente","integrationType":"AI_AGENT","preset":"AI_AGENT"}'     # → clientId + clientSecret (uma vez)
# 5) token da integração
TOKEN=$(curl -s -u "$CLIENT_ID:$CLIENT_SECRET" -d grant_type=client_credentials $CORE/oauth/token | jq -r .access_token)
curl -H "Authorization: Bearer $TOKEN" $CORE/api/v1/integrations/me
```

### Integrações: rotacionar, desativar, revogar

`POST /api/v1/integrations/{id}/rotate-secret` (o secret antigo para na hora), `/disable` (reversível; sem novos tokens), `/enable`, `/revoke` (definitivo), `PATCH` (nome/descrição/scopes),
`GET /{id}/events`, `GET /me`, `POST /heartbeat`. Scopes: `messages:read|send|receive`, `channels:read|manage`, `contacts:read`, `groups:read`, `callbacks:receive`, `audit:read`, `tasks:create|execute`
(fora da allowlist → 422; agentes de IA não recebem `channels:manage`/`audit:read`). Eventos: `INTEGRATION_CREATED|UPDATED|SCOPE_CHANGED|SECRET_ROTATED|DISABLED|ENABLED|REVOKED|TOKEN_ISSUED|TOKEN_DENIED`, `HEARTBEAT`.

### Usuários, papéis e sessões

`GET /api/v1/dashboard-users`, `POST …/invite`, `PATCH …/{id}/role`, `POST …/{id}/disable|enable`, `DELETE …/{id}`, `GET …/sessions`, `POST …/sessions/revoke-all`, `DELETE …/sessions/{id}`,
`POST /api/v1/dashboard-auth/logout-all`. `OWNER` gerencia todos; `ADMIN` só `OPERATOR/VIEWER/BILLING`; ninguém altera a si mesmo; o tenant mantém ≥ 1 `OWNER`. Trocar papel/desativar encerra as sessões do usuário.
Login: senha + TOTP; 5 falhas bloqueiam 15 min; todo login/falha/bloqueio é auditado; login de IP novo notifica o usuário por e-mail.

### Auditoria

`GET /api/v1/audit-events?from=&to=&action=&actor=&integrationId=&resourceType=&resourceId=&result=&requestId=&q=&page=&size=` e `/audit-events/export?format=csv|json`
(permissão `audit:read`; VIEWER+ e tokens técnicos). Cada mudança administrativa grava tenant, ator, integração, ação, recurso, resultado (`SUCCESS|FAILURE|DENIED`), `request_id`, IP e erro sanitizado;
a tabela é **append-only** (trigger). Use o `X-Request-Id` de uma resposta para achar tudo o que aquela requisição fez.

### Rate limiting

`429` + `Retry-After` + `{"code":"rate_limited","message":"too many requests"}`. Limites por IP, tenant, integração, `client_id` (`/oauth/token`), endpoint (login, reset, convite, criação/rotação de integração,
callbacks, envio, heartbeat) e canal, todos por env `MESSAGING_RATE_LIMIT_*` (ver `application.yml`). Com `MESSAGING_REDIS_URL` o contador é compartilhado entre instâncias; se o Redis cair, cai para memória
por instância (métrica `rate_limiter_degraded`). Atrás de proxy: `MESSAGING_FORWARD_HEADERS_STRATEGY=native` só se o proxy sobrescrever `X-Forwarded-For`.

### Observabilidade

Logs JSON com `request_id`, `tenant_id`, `integration_id`, `trace_id`, `endpoint`, `status`, `duration_ms`, `error_code`; métricas Prometheus em `/actuator/prometheus` (Bearer `MESSAGING_METRICS_TOKEN`; 404 sem token);
health/readiness/liveness; tracing OTel opt-in. Painel Grafana e alertas em `docs/`. Detalhes em `docs/OBSERVABILITY.md`.

### Backup e restauração

```bash
BACKUP_DIR=/var/backups/messager BACKUP_PASSPHRASE_FILE=/etc/messager/backup.pass ./scripts/backup-postgres.sh     # diário (cron), GFS 14d/8sem/12m
./scripts/backup-config.sh                                                                                   # .env com as chaves AES, separado do dump
./scripts/restore-postgres.sh backups/messager-….dump.enc                       # restore test em base scratch (padrão, seguro)
./scripts/restore-postgres.sh backups/messager-….dump.enc --into-production --yes-overwrite   # DESTRUTIVO, pare o core antes
```
Detalhes: `docs/BACKUP_POLICY.md` e `docs/DISASTER_RECOVERY.md`. **Sem as chaves AES o dump não recupera credenciais de canais nem TOTP.**

### Limitações conhecidas (SaaS)

Sem billing/planos (por design). JWT HS256 com segredo único. Sem re-encriptação automática ao trocar chaves AES. Sessões revogadas valem em ≤ 5 s; tokens de integração já emitidos vivem até 15 min.
Rate limit em memória por instância quando não há Redis. Migrations V1–V10 intactas; V11–V14 aditivas (rollback de imagem funciona, com a ressalva do V12 em `docs/RELEASE.md`). O backup incremental (WAL/PITR) está
documentado mas não automatizado. Tracing é opt-in e o exportador OTLP não foi validado contra um collector real neste ambiente.

## Estado atual

Ver `docs/adr/` para as decisões de arquitetura. W0–W9 concluídas (esqueleto, domínio, OAuth2,
registro de canal, pareamento WhatsApp real, recebimento de mensagens com idempotência
comprovada, fila de outbound, entrega de callback assinada) — todas com teste automatizado
verde contra Postgres real; pareamento e recebimento também validados ao vivo com WhatsApp de
verdade. Envio real e callback real (fora do CI) cobertos pelos mesmos testes de integração,
que já exercitam o worker de verdade (`@Scheduled`), não só a lógica isolada. **W8
(anti-spam/allowlist) concluída** — allowlist de contatos e rate limit de outbound, ambos
com teste automatizado. O dashboard SPA de operação vive em `dashboard/` (versionado junto
com a API que consome). Conectores de sistemas externos são mantidos nos repositórios de quem
os consome, não aqui. A nova fatia de Telegram, grupos e scopes foi validada
com Postgres descartável e API Telegram simulada; ainda não foi testada com token de bot real.

## Limitações conhecidas

- Telegram ainda não suporta mídia, chats de grupo, reconexão/alerta explícito de token revogado
  ou coordenação de pollers entre múltiplas réplicas. O polling é idempotente quanto a mensagens
  duplicadas, mas deve rodar em apenas uma instância do core por bot.
- Discord usa Gateway persistente, mas não houve teste com bot real nesta entrega; exige
  `MESSAGE_CONTENT`, não processa mídia e cada canal abre uma sessão JDA própria. Coordenação
  de múltiplas réplicas e quotas de IDENTIFY ainda não foram implementadas.
- Email usa SMTP/IMAP com senha de app, sem OAuth2 ou suporte a anexos/HTML. O cabeçalho
  `From` não autentica o remetente: inbound é auditado, mas não dispara callbacks automáticos.
  Mudanças de `UIDVALIDITY` podem fazer o polling reexaminar mensagens antigas.
- SMS Twilio exige conta/número ativos e webhook HTTPS público. O limite por hora é
  best-effort, não uma reserva transacional; confirme custos e configure teto na Twilio.
- Impressão suporta apenas impressoras IPP que anunciam PDF; não há descoberta automática,
  acompanhamento do job ou spool durável. O teste envia uma página física ao dispositivo.
- `AUTOMATION_OUTBOUND`/`BROADCAST` ainda não são aplicados ao envio legado.
- Grupos aqui são listas internas de contatos, não grupos de WhatsApp ou servidores Discord.
- WhatsApp e Telegram suportam apenas texto individual; mídia não está incluída.
- Outbound e callbacks usam polling Postgres a cada ~2s, não uma fila de baixa latência.
- Uma queda entre persistir inbound e enfileirar callback pode deixar uma mensagem sem callback.
- Não há endpoint de exclusão de `ChannelIdentity`. Para sobras `PENDING_PAIRING`/`DISCONNECTED`,
  use um procedimento SQL aprovado que remova as referências relacionadas; nunca apague canal ativo.

### Cloudflare Access por webhook

No painel **Webhooks**, depois de criar o webhook, abra **Cloudflare Access** para cadastrar ou remover um service token opcional. A API `PUT /api/v1/callbacks/{id}/cloudflare-access` recebe `clientId` e `clientSecret`; `DELETE` remove. Ambas exigem permissão de gerenciamento e pertencimento ao tenant. Os campos são cifrados com `MESSAGING_CHANNEL_CREDENTIAL_KEY`, não retornam em consultas e não são registrados em logs. Uma URL HTTPS é obrigatória. As credenciais ficam vinculadas à URL no momento do cadastro; se a URL mudar, a entrega falha até serem atualizadas ou removidas. O token de assinatura HMAC é independente. Preserve um backup seguro da chave de cifragem: perdê-la torna os segredos irrecuperáveis.
