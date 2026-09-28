# Segurança do Messager

Modelo de segurança do `messaging-core` e do dashboard. Para reportar uma vulnerabilidade, contate o mantenedor por canal privado (não abra issue pública).

## Identidades e tokens

| Tipo (`token_use`) | Como obtém | Claims relevantes | Uso |
| --- | --- | --- | --- |
| `integration` | `client_credentials` com o client de uma **integração** | `tenant_id`, `integration_id`, `scope[]` | Máquinas (agentes de IA, CRM…): só o que o `scope` permite |
| `technical` | `client_credentials` do **tenant** (legado) | `tenant_id`, `scope` fixo (`messages:send channels:manage callbacks:manage`) | Compatibilidade com integrações antigas; leitura implícita |
| `dashboard` | Senha + TOTP (humano) | `sub` (usuário), `tenant_id`, `role`, `sid` (sessão) | Console; permissões pelo papel |

JWT HS256 (`MESSAGING_JWT_SECRET` ≥ 32 bytes aleatórios), 15 min, `iss`/`aud` validados. Tokens de dashboard exigem que a **sessão** (`sid`)
esteja ativa, o usuário `ACTIVE` e o `role` igual ao atual no banco (cache de 5 s): logout, revogação, desativação e troca de papel valem em segundos.

### Regras de isolamento

- O tenant vem **somente** do JWT (`TokenClaims`); nunca de body, query ou path. Claim ausente/malformado → `403`.
- Todo SQL de recurso filtra por `tenant_id`. Recurso de outro tenant responde `404` (indistinguível de inexistente). Coberto por `TenantIsolationIT`,
  `WebhookDeliveryIT`, `UserManagementIT`, `MessagingApiIT`.
- Chaves de idempotência de mensagens são por tenant. Auditoria, webhooks, sessões, usuários, integrações: tudo tenant-scoped.
- Integração **não** acessa endpoints administrativos (integrações, usuários, canais, auditoria sem `audit:read`) nem amplia os próprios scopes.

## Autorização (RBAC)

Papéis humanos: `OWNER`, `ADMIN` (tudo), `OPERATOR` (mensagens, contatos, grupos; leitura do resto), `VIEWER` (leitura + auditoria), `BILLING` (reservado; sem acesso
operacional). `ADMIN` só concede/gerencia `OPERATOR`/`VIEWER`/`BILLING`; ninguém altera a si mesmo; o tenant mantém ≥ 1 `OWNER`.
Permissões: `channels|contacts|groups|callbacks|integrations|printers:{read,manage}`, `messages:{read,send}`, `audit:read`, `users:manage`, `system:read`.
`X:manage` implica `X:read`. A matriz vive em `Permissions`/`DashboardRole` (backend) e é **espelhada** no dashboard apenas para esconder botões — o servidor decide.

Scopes de integração permitidos (allowlist): `messages:read|send|receive`, `channels:read|manage`, `contacts:read`, `groups:read`, `callbacks:receive`, `audit:read`, `tasks:create|execute`.
Fora da allowlist → `422 invalid_scope`. Agentes de IA não recebem `channels:manage`/`audit:read`.

## Segredos

| Segredo | Armazenamento | Exibição |
| --- | --- | --- |
| `client_secret` de integração/tenant | **hash BCrypt** | Uma vez (criação/rotação) |
| Secret de webhook | **AES-256-GCM** (`MESSAGING_CHANNEL_CREDENTIAL_KEY`); plaintext só em dev sem chave (aviso no startup/health) | Uma vez |
| Credenciais de canais (bot tokens, SMTP, Twilio) | AES-256-GCM | Nunca |
| TOTP | AES-256-GCM (`MESSAGING_DASHBOARD_MFA_KEY`) | Só no enrolamento |
| Senhas humanas | BCrypt; 12–64 caracteres | Nunca |
| Tokens de convite/reset/refresh | Só o SHA-256 no banco; single-use | Link por e-mail |

Nunca são logados: `client_secret`, `access_token`, secrets de webhook, credenciais de provider, senhas, texto de mensagens. O log de acesso registra apenas método +
*template* da rota (sem IDs, sem query string, sem headers). `AuditSanitizer` redige `Bearer …`, JWTs e pares `secret|token|password=…` antes de gravar na auditoria.
`SmokeTest` e `ObservabilityIT` verificam ausência de segredos nos logs; `WebhookDeliveryIT`/`IntegrationLifecycleIT` no banco e nas respostas posteriores.

Chaves: gere com `openssl rand -base64 32` (32 bytes em **Base64**, não hex). **Perder a chave impede ler credenciais/TOTP existentes** — inclua-as no backup de
configuração (`scripts/backup-config.sh`), guardado separado do dump do banco (ver `BACKUP_POLICY.md`). Rotação: gere nova chave, reprocesse com janela de manutenção
(re-cadastro das credenciais de canal; webhooks: `rotate-secret`); não há re-encriptação automática nesta versão.

## Autenticação humana

Senha (BCrypt) → TOTP obrigatório → sessão. Refresh token em cookie `HttpOnly` (`Secure` em produção — `MESSAGING_DASHBOARD_SECURE_COOKIE=true`), rotacionado, uso único,
com marcador `X-Dashboard-Request`. Bloqueio de 15 min após 5 falhas; rate limit por e-mail+IP (banco) e por IP (limiter). Cada login/falha/bloqueio/reset/logout é auditado; **novo IP → e-mail de notificação**.
Reset de senha e desativação/remoção revogam todas as sessões; “Sair de tudo” (`POST /dashboard-auth/logout-all`) encerra as do próprio usuário; administradores revogam sessões do tenant.

## Webhooks

`X-Signature: sha256=HMAC_SHA256(secret, timestamp + "." + corpo)` (contrato v2), timestamp com janela de 5 min e `X-Webhook-Id` estável para deduplicar (replay).
Envio: timeout 5 s/10 s, **sem seguir redirects**, corpo da resposta descartado, revalidação do destino a cada envio (anti DNS-rebinding), bloqueio de link-local/multicast/`0.0.0.0`,
URLs sem credenciais. Falhas: retry exponencial, dead-letter, pausa automática. Recomenda-se `MESSAGING_WEBHOOK_REQUIRE_HTTPS=true` em produção. Em **SaaS público** ligue também
`MESSAGING_WEBHOOK_BLOCK_PRIVATE_NETWORKS=true` (recusa loopback, RFC1918/ULA e CGNAT — evita que um tenant use webhooks para alcançar serviços da sua rede interna) e liste em
`MESSAGING_WEBHOOK_ALLOWED_HOSTS` só os nomes internos legítimos (ex.: `nome-do-servico-consumidor`).

## Proteção contra abuso

Rate limit por IP, tenant, integração, `client_id`+IP (o client id não verificado nunca é chave isolada: ninguém esgota o orçamento alheio), endpoint e canal (Redis compartilhado; fallback em memória se o Redis cair — ver `OBSERVABILITY.md`), com `429` + `Retry-After`.
Endpoints sensíveis (token, login, reset, convite, criação/rotação de integração, callbacks, envio, heartbeat) têm limites próprios. Atrás de proxy reverso, defina
`MESSAGING_FORWARD_HEADERS_STRATEGY=native` **somente** se o proxy sobrescrever `X-Forwarded-For` (senão o IP é forjável).

## Auditoria

`audit_events` é **append-only por trigger** (UPDATE/DELETE falham) e registra tenant, ator, integração, ação, recurso, resultado (`SUCCESS|FAILURE|DENIED`), `request_id`, IP, erro sanitizado e
timestamp. Negações de acesso (`403`) de tokens válidos geram `ACCESS_DENIED`. Consulta filtrável e exportável (`/api/v1/audit-events[/export]`, CSV com neutralização de fórmulas).

## Cabeçalhos e superfície

API: `X-Request-Id` em toda resposta; CORS restrito às origens do dashboard (`messaging.cors.allowed-origins`). Dashboard (nginx): CSP restritiva (`connect-src` só a API configurada),
`X-Frame-Options: DENY`, `nosniff`, `Referrer-Policy: no-referrer`. Actuator: `/actuator/health*` só com status; `/actuator/prometheus` exige `MESSAGING_METRICS_TOKEN` (sem token = 404).
Swagger/OpenAPI são públicos por decisão (descrevem, não executam).

## Containers e supply chain

Imagens **pinadas por digest**, executam como **não-root** (uid 10001 / nginx uid 101), `HEALTHCHECK`, `cap_drop: ALL`, `no-new-privileges`, filesystem somente leitura (+ tmpfs `/tmp`), sem segredos na imagem.
CI: CodeQL (SAST), gitleaks, Trivy (dependências e imagens), `npm audit`, SBOM CycloneDX, migrations append-only e smoke test do compose.

## Limitações conhecidas

- JWT HS256 com segredo compartilhado (uma chave assina e valida). Migrar para chaves assimétricas/JWKS é o próximo passo se terceiros precisarem validar tokens.
- O `tenant` técnico legado tem escopo largo (equivale a “admin de máquina”); prefira integrações com scopes mínimos.
- Sem re-encriptação automática ao trocar chaves AES; sem WAF/antivírus de anexos (não há upload).
- Por padrão (compat. com Docker) os webhooks podem apontar para redes privadas; só link-local/metadata/`0.0.0.0` são sempre bloqueados. Em SaaS público ative `MESSAGING_WEBHOOK_BLOCK_PRIVATE_NETWORKS` e restrinja o egress do container.
- Sessões revogadas valem em até 5 s (cache por instância). Tokens de **integração** já emitidos vivem até 15 min após desativar/rotacionar.
