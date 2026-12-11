# Changelog

Formato [Keep a Changelog](https://keepachangelog.com/pt-BR/1.1.0/); versionamento [SemVer](https://semver.org/lang/pt-BR/).

## [Não lançado] — Mensagens ricas e contatos

### Adicionado
- **Reparar o mesmo canal de WhatsApp** (`POST /api/v1/channels/{id}/repair`, `channels:manage`; botão
  "Reparear (mesmo canal)" no painel). Serve para quando o aparelho vinculado para de receber.
  - O sidecar desconecta o aparelho atual e guarda a sessão antiga em `sessions/.reparo` (3 por canal, modo 700).
  - Mostra um QR novo no **mesmo UUID** e só aceita a mesma conta: outra conta é desconectada e gera `NUMBER_MISMATCH`.
  - Auditoria `CHANNEL_REPAIR_REQUESTED`. Sem migração.
  - Plano B no terminal: `scripts/whatsapp-reparar-terminal.cjs`.
- **Resposta no chat próprio** (canal `WHATSAPP_SELF_APPROVAL_CHANNEL_ID`):
  - cada `APROVAR`/`REJEITAR` recebe "✅ Pombo recebeu…" ou "ℹ️ já tinha recebido" ou "⚠️ não conseguiu registrar";
  - `POMBO TESTE` recebe "🕊️ Pombo ouvindo — HH:MM" e não vai ao core;
  - `WHATSAPP_SELF_APPROVAL_ACK=0` desliga;
  - o status da sessão mostra `lastSelfMessageAt`.
- `scripts/whatsapp-filtrar-log.py`: log do sidecar sem telefone, LID nem texto.

### Alterado
- Logs de diagnóstico do chat próprio (`selfApprovalDiagnostic`) só com `WHATSAPP_SELF_APPROVAL_DIAGNOSTIC=1`.
  Mensagens de protocolo (sincronização de histórico) não geram mais linha `selfApproval`.
- Eventos de um socket já substituído (reparo, reconexão) não mexem mais na sessão atual.

- **Mensagens ricas** (V15): `POST /api/v1/messages` aceita `subject`, `html` e `attachments[]`
  (`{filename, contentType, contentBase64}`).
  - Limites: até 10 arquivos, 10 MB no total; tipos pdf/png/jpeg/csv.
  - **E-mail:** assunto, texto + HTML (`multipart/alternative`) e anexos.
  - **WhatsApp:** os anexos saem como documento, e o texto vira a legenda do primeiro.
  - Os demais canais recusam com 400.
  - A idempotência também compara assunto, HTML e arquivos.
- **Adicionar contato** pelo painel e por `POST /api/v1/contacts` (`contacts:manage`).
  - O contato entra **bloqueado**.
  - WhatsApp em dígitos com DDI, SMS em E.164, e-mail em minúsculas.
- **Aviso de DDI**: o painel avisa quando um número de WhatsApp/SMS parece não ter o 55. Só avisa, nunca corrige.

- **Foto recebida no WhatsApp** (jpeg/png/webp, até 5 MB, legenda vira o texto): o sidecar baixa a imagem e o core
  guarda (`inbound_attachments`, V16) **só de contato permitido**; o callback v2 leva `message.attachments`
  (`filename`, `contentType`, `size`, `contentBase64`). Foto sem legenda grava o texto `[imagem]`. O contrato v1 não muda.

- **Editar e apagar mensagem já enviada** (WhatsApp): `PATCH /api/v1/messages/{id} {text}` (até 15 min depois de
  enviada) e `DELETE /api/v1/messages/{id}` (apaga para todos, até 48 h), com `messages:send`. Na fila ainda →
  409 `not_sent_yet` (tente de novo); fora da janela → 409 `edit_window_closed` / `delete_window_closed`. O sidecar ganhou
  `POST /sessions/{id}/messages/{waId}/edit` e `/delete`.
- **Vídeo no WhatsApp**: anexo `video/mp4` vai como vídeo que toca no chat (não como documento). Anexos até **16 MB** no
  total (era 10 MB).

- **Quando a integração não responde, o pombo responde a pessoa** (texto por integração, `GET/PUT
  /api/v1/integrations/{id}/offline-replies`, painel → Editar integração): na 1ª falha de entrega de uma mensagem recebida
  (no máximo 1 vez a cada 10 min por contato) e quando desiste da entrega. Vazio = desligado. V17.
- **Callback pausado sozinho volta sozinho**: a cada 2 min, callback pausado por falhas seguidas
  (`AUTO_CONSECUTIVE_FAILURES`) recebe o evento de teste assinado; respondeu 2xx → retoma (`CALLBACK_AUTO_RESUMED`).
  Pausa manual nunca é retomada.
- **`message.sentAt` no callback v2**: quando a pessoa mandou, pelo relógio do WhatsApp (V17 `inbound_messages.sent_at`).

### Corrigido
- **Mensagem mandada enquanto o sidecar estava fora se perdia**: o Baileys entrega essas mensagens como `append` e o
  sidecar só aceitava `notify`. Agora aceita `append` de até 12 h (não minha, conversa individual).
- **WhatsApp não enviava** (`failed to reach WhatsApp sidecar`): o `jackson-dataformat-xml` do SDK do Twilio fazia o
  RestClient mandar o corpo em **XML**, e o sidecar respondia 400. Agora o envio declara `application/json`.
- **`last_error` com a causa:** agora diz a causa real (`WhatsApp sidecar answered HTTP 502: session … is not connected`),
  não só "failed to reach".
- **Mensagem recebida com o número em dígitos** (`5541…`), também quando vem de conta LID (`remoteJidAlt`/`senderPn`). O
  contato criado por mensagem recebida é o mesmo usado no envio.
- **Sidecar reiniciado ficava sem WhatsApp:** a sessão vive só na memória, e o canal seguia `CONNECTED` no core sem
  receber nem enviar nada (e o detalhe do canal dava 500 `session not found`). Agora, ao subir, o sidecar reabre as sessões
  já pareadas (`creds.json` com `me` no volume de sessões), sem QR novo.

## [Não lançado] — Preparação SaaS (multi-tenant, sem billing)

### Adicionado
- **Isolamento e erros**: `X-Request-Id` em toda resposta (propagado/gerado, validado); erros sempre `{code,message}` (401/403/404/409/422/429/500); `TokenClaims` centraliza tenant/integração do JWT;
  RBAC com papéis `OWNER/ADMIN/OPERATOR/VIEWER/BILLING` e permissões por recurso; leituras exigem permissão (tokens técnicos mantêm leitura implícita).
- **Auditoria** enriquecida (integração, resultado, `request_id`, IP, erro sanitizado), **append-only por trigger**, `ACCESS_DENIED`, filtros/paginação/exportação CSV+JSON. (V11)
- **Integrações**: `PATCH`, `revoke`, `events`, preset de agente de IA, slug validado, scopes por tipo, eventos `INTEGRATION_*` (tenant + integração), tokens negados auditados, estatísticas (eventos/falhas).
- **Webhooks profissionais** (V12): `GET/PATCH /callbacks`, `test`, `retry`, `pause`, `resume`, `rotate-secret`, entregas e tentativas; cabeçalhos `X-Webhook-Id/Timestamp/Attempt`; assinatura `timestamp.corpo` (contrato v2, legado v1 preservado);
  retry exponencial, dead-letter, pausa automática, timeout, sem redirects, anti-SSRF; secrets **cifrados** (AES-GCM); evento persistido (`domain_events`) + idempotência por (webhook, evento).
- **Eventos/mensagens** (V13): `GET /messages/inbound`, `Idempotency-Key` (por tenant), `contact_not_allowed` para integrações, auditoria de envios, `integration_id` em mensagens.
- **Rate limiting** por IP/tenant/integração/client_id/endpoint/canal (Redis com fallback em memória), `429` + `Retry-After`, configurável por env.
- **Usuários e sessões** (V14): `/dashboard-users` (listar, convidar, papel, desativar/reativar, remover), sessões revogáveis, logout global, auditoria de login, bloqueio por falhas, notificação de novo login.
- **Observabilidade**: logs JSON, Micrometer/Prometheus (13 famílias + gauges), health/readiness/liveness com verificações, `GET /api/v1/system/health`, OpenTelemetry (opt-in), Grafana e alertas.
- **Backup/DR**: `backup-postgres.sh`, `restore-postgres.sh`, `backup-config.sh`, `test-backup-restore.sh`; políticas e runbooks.
- **API**: contrato OpenAPI padronizado (respostas de erro, `X-Request-Id`, paginação) e validado por teste.
- **CI/CD**: pipeline com testes, Testcontainers, SAST, dependências, imagens, SBOM, migrations append-only, smoke test do compose.

### Alterado
- Chave de idempotência de mensagens agora é **por tenant** (antes global). Imagens pinadas por digest, não-root, com HEALTHCHECK; compose com `cap_drop`, `no-new-privileges`, filesystem read-only; Redis realmente usado.
- `POST /callbacks` valida a URL; `GET /audit-events` passa a exigir `audit:read` (limite 100).
- Health de e-mail do Spring desligado (SMTP opcional).

### Corrigido
- Criar integração sem `description` causava 500 (NOT NULL). `IllegalStateException` deixa de virar 500 (409). `ErrorResponse` referenciado no OpenAPI agora existe no documento.

### Segurança
- Vazamento de existência/estado entre tenants via `clientMessageId` global corrigido. Segredos de webhook deixaram de ficar em texto claro (com chave configurada).

### Fora de escopo (intencionalmente)
Billing, planos, trial, Stripe/Mercado Pago, faturas, cobrança, bloqueio por inadimplência. O papel `BILLING` e a permissão `billing:read` são apenas reservas para essa etapa.

## Migrations desta versão
`V11__audit_enrichment`, `V12__webhooks_hardening`, `V13__messages_tenant_scope`, `V14__dashboard_rbac_sessions` (V1–V10 intactas).
