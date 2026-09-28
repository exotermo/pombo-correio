# Changelog

Formato [Keep a Changelog](https://keepachangelog.com/pt-BR/1.1.0/); versionamento [SemVer](https://semver.org/lang/pt-BR/).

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
