# Messager — baseline SaaS (Fase 0)

Data: 2026-09-24. Registro do estado **antes** das mudanças desta rodada. Nenhum billing/plano/pagamento
faz parte do escopo.

## Resultado do baseline

| Verificação | Resultado |
| --- | --- |
| `mvn verify` (messaging-core, JDK 21.0.12) | OK — 44 testes unitários + 33 ITs (Testcontainers, `postgres:17-alpine`) |
| `npm test` (dashboard) | OK — 5 testes |
| `npm run build` (tsc + vite) | OK |
| `npm run lint` (oxlint) | 0 erros; 7 warnings pré-existentes (`set-state-in-effect`, `only-export-components`) |
| `docker compose config --quiet` | OK nos dois repositórios |

Observação de ambiente: `messaging-core/target/` continha artefatos pertencentes ao `root` (build via Docker),
o que quebrava `mvn` local. O diretório foi renomeado para `target.root-owned.bak/` (ignorado no git) e o
Maven recriou `target/`. `mvn` exige JDK 21 (`~/.sdkman/candidates/java/21.0.12-tem`); o default do shell é JDK 17.

## Estado atual

### Endpoints (messaging-core)
- Público: `POST /oauth/token`, `/actuator/health/**`, `/actuator/info`, `/v3/api-docs`, `/swagger-ui*`,
  `POST /api/v1/admin/tenants`, `POST /api/v1/admin/dashboard-invitations` (X-Admin-Token),
  `POST /internal/whatsapp/*` (token interno), `POST /webhooks/twilio/{channelId}` (assinatura Twilio).
- Dashboard auth: `POST /api/v1/dashboard-auth/{login,activate,mfa/setup,mfa/confirm,mfa/verify,password-reset/request,password-reset/confirm,refresh,logout,invitations}`, `GET .../me`.
- Recursos: channels (POST, GET, GET/{id}, POST/{id}/cancel), contacts (GET, allow, block, GET/PUT scopes),
  groups (CRUD + members), printers (POST, GET, GET/{id}, DELETE, test-print), messages (POST, GET/{id}),
  callbacks (**somente** `POST`), audit-events (GET), integrations (POST, GET, GET/{id}, GET/me, enable, disable,
  rotate-secret, heartbeat).

### Migrations Flyway (schema `messaging_core`)
V1 core, V2 callback_deliveries, V3 contact allowed, V4 groups/scopes/credentials, V5 dashboard auth,
V6 email poll offsets, V7 network printers, V8 outbound client id, V9 audit_events, V10 integrations.
Nenhuma é editada nesta rodada; tudo novo entra como V11+.

### Scopes e autenticação
- Tenant `client_credentials` ("technical"): scopes fixos `messages:send channels:manage callbacks:manage`.
- Integração: `token_use=integration`, claims `tenant_id`, `integration_id`, `scope[]`; allowlist de 11 scopes
  (`IntegrationUseCase.ALLOWED_SCOPES`); integração desativada não emite token (SQL filtra `status='ACTIVE'`).
- Humano: senha (BCrypt) + TOTP → `token_use=dashboard`, `role` ∈ {ADMIN, VIEWER}; refresh em cookie HttpOnly.
- JWT HS256 único, 15 min.

### Callbacks / workers
`callback_subscriptions` (url + secret em **texto claro**) → `callback_deliveries` (fila Postgres com lease,
retry, `max_attempts=5`). `CallbackWorker` (poll 2 s) e `OutboundWorker`. Assinatura `X-Signature: sha256=HMAC(secret, body)`.

### Limites, logs e métricas existentes
- Rate limit: 20 msg/min por conversa; SMS/hora por canal; login humano via tabela `dashboard_auth_rate_limits`.
- Logs: SLF4J textual, sem request id nem tenant; sem MDC.
- Métricas: apenas `/actuator/health,info`. Redis está no compose, mas **não é usado** pelo código.

## Riscos e gaps (vs. objetivo SaaS)

| # | Gap | Fase |
| --- | --- | --- |
| 1 | Sem `X-Request-Id`; erros de framework/401/403 fora do formato `{code,message}` | 1 |
| 2 | `GET /audit-events`, `GET /integrations` acessíveis a qualquer token autenticado (inclusive integração sem `audit:read`) | 1 |
| 3 | Leituras (`GET channels/contacts/groups/messages`) sem checagem de scope | 1 |
| 4 | `callback_subscriptions.secret` em texto claro no banco | 3 |
| 5 | Callbacks: sem timestamp/replay, sem `X-Webhook-Id`, sem histórico de tentativas, sem pausa, sem dead-letter consultável, sem endpoints de gestão (list/get/test/retry/pause/resume/deliveries), timeout do HTTP client indefinido | 3 |
| 6 | Sem `GET /messages/inbound`, sem `Idempotency-Key` HTTP (existe `clientMessageId`), payload de evento fora do contrato v1 | 4 |
| 7 | Rate limit só por conversa; nada em `/oauth/token`, criação/rotação de integração, heartbeat, callbacks | 5 |
| 8 | Roles humanos só ADMIN/VIEWER; sem gestão de usuários/sessões; sem lock visível de conta na API | 6 |
| 9 | Sem métricas Micrometer/Prometheus, sem logs estruturados, sem readiness detalhado, sem tracing | 7 |
| 10 | Sem backup/restore, sem DR | 8 |
| 11 | Paginação inexistente/ad hoc; sem OpenAPI completo para endpoints novos | 9 |
| 12 | Dashboard sem telas de usuários/sessões/saúde/eventos; auditoria sem filtros | 10 |
| 13 | Sem CI; imagem `mailpit:latest` não pinada; sem SBOM/scan | 11 |
| 14 | Auditoria só registra tenant/ator/ação/recurso/detalhes; faltam resultado, request_id, IP, integração | 1 |

## Plano de execução
Fases 1→11 na ordem do pedido, cada uma com testes (unit + IT Testcontainers + segurança), OpenAPI e README.
Restrições: migrations só novas (V11+), nenhum commit, sem tocar Hermes, sem billing.

---

# Resultado da rodada (2026-09-24)

Esta seção fecha o ciclo do baseline acima. Fonte de verdade dos detalhes: `CHANGELOG.md`, `docs/SECURITY.md`, `docs/OBSERVABILITY.md` e o README.

## Gaps do baseline → estado final

| # | Gap | Estado |
| --- | --- | --- |
| 1 | Request ID e erros `{code,message}` | ✅ `X-Request-Id` em toda resposta; erros padronizados (inclui 401/403/500/404 de rota) — `RequestIdIT`, `TenantIsolationIT` |
| 2/3 | Leitura sem permissão (audit, integrations, channels…) | ✅ permissão por rota + papéis; leitura implícita só p/ tokens técnicos (compat.) |
| 4 | Secret de webhook em texto claro | ✅ AES-GCM; migração no boot (com chave); aviso/health se sem chave |
| 5 | Webhooks sem gestão/retry/replay | ✅ 12 endpoints, retry exponencial, dead-letter, pausa automática, assinatura `timestamp.corpo`, anti-SSRF, histórico de tentativas |
| 6 | Sem inbound listing/Idempotency-Key/contrato | ✅ `GET /messages/inbound`, `Idempotency-Key` por tenant (corrigido vazamento cross-tenant), contrato `MESSAGE_RECEIVED` |
| 7 | Rate limit só por conversa | ✅ IP/tenant/integração/client_id/endpoint/canal; Redis + fallback |
| 8 | Roles/sessões | ✅ 5 papéis, gestão de usuários, sessões revogáveis, logout global, auditoria de login, notificação |
| 9 | Sem métricas/logs estruturados/tracing | ✅ Micrometer/Prometheus (13 famílias), JSON logs, health completo, OTel (opt-in), Grafana/alertas |
| 10 | Sem backup/DR | ✅ scripts + políticas + drill automatizado (`test-backup-restore.sh`) |
| 11 | Paginação/OpenAPI | ✅ paginação uniforme e contrato OpenAPI testado (`OpenApiContractIT`) |
| 12 | Dashboard | ✅ 8 telas novas + rastreabilidade com filtros/export; E2E em navegador real com axe |
| 13 | CI/imagens | ✅ pipeline, digests, não-root, healthcheck, SBOM, smoke e drills (workflows não executados no GitHub neste ambiente) |
| 14 | Auditoria incompleta | ✅ integração, resultado, `request_id`, IP, erro sanitizado, append-only por trigger |

## Verificações executadas nesta rodada

`mvn verify` (unitários + Testcontainers/Postgres+Redis reais) · `npm test/lint/build` · `scripts/smoke-test.sh` (stack real em containers) · `scripts/test-backup-restore.sh` ·
`scripts/test-upgrade.sh` (banco V10 com dados legados → V14) · E2E Chromium do dashboard (`messager-dashboard/e2e/run-e2e.sh`, axe: 0 violações sérias/críticas) ·
`docker compose config` nos dois repositórios · build das três imagens · SBOM CycloneDX.
