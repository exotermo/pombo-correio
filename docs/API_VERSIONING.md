# Versionamento e compatibilidade da API

## Regras

- A API pública vive sob **`/api/v1`**. O contrato é o documento OpenAPI (`/v3/api-docs`, UI em `/swagger-ui.html`), validado em CI
  (`OpenApiContractIT` + lint) e exportado como artefato de cada build (`messaging-core/target/openapi.json`).
- **Dentro da v1 só mudanças compatíveis**: novos endpoints, novos campos opcionais em requests, novos campos em responses, novos valores
  de enum documentados como “extensíveis” **não** — enums existentes não ganham valores sem aviso. Clientes devem **ignorar campos desconhecidos**.
- **Mudança incompatível** (remover/renomear campo, mudar tipo/semântica, apertar validação, remover endpoint) exige **`/api/v2`**, com a
  v1 mantida por no mínimo 6 meses e anunciada no `CHANGELOG.md`.
- Endpoints fora de `/api/v1` são operacionais e podem mudar sem aviso: `/oauth/token` (contrato OAuth2 estável), `/actuator/**`,
  `/internal/**` (só sidecar), `/webhooks/**` (provedores).

## Convenções da v1

| Tema | Regra |
| --- | --- |
| Erros | Sempre `{"code","message"}` com `code` estável (ex.: `forbidden`, `not_found`, `validation_error`, `rate_limited`, `conflict`, `invalid_scope`). Nunca ecoa entrada do usuário nem detalhes internos. |
| Correlação | Toda resposta traz `X-Request-Id` (UUID). Envie o seu para propagá-lo; valores inválidos são substituídos. |
| Paginação | `page` (0-based), `size` (padrão 25, **máx. 100**), `sort=campo,asc\|desc` (allowlist por endpoint; campo inválido → 400). O corpo continua sendo um **array**; totais em `X-Total-Count`, `X-Page`, `X-Page-Size`. |
| Filtros | Query params opcionais, tipados; valor inválido → 400. Ex.: `status`, `q`, `from`/`to` (ISO-8601), `integrationId`, `requestId`. |
| Idempotência | `Idempotency-Key` em `POST /api/v1/messages` (escopo do tenant). O campo legado `clientMessageId` equivale à chave. |
| Rate limit | `429` + `Retry-After` (≤ 30) + `{"code":"rate_limited","message":"too many requests"}`. |
| Autorização | `401` sem/expirado, `403` sem permissão (`operation is not allowed`), `404` também para recursos de **outro tenant** (não revela existência). |
| Datas | ISO-8601 UTC. IDs: UUID. |

## Contratos de webhook

`callbacks.contractVersion` versiona o formato **enviado**: **1** (legado: `inbound_message`, assinatura só do corpo) e **2** (envelope
`MESSAGE_RECEIVED`, assinatura `timestamp.corpo`). Webhooks existentes ficam em 1 até o cliente migrar (`PATCH`, irreversível).

## Compatibilidade retroativa desta versão

Nenhum endpoint anterior foi removido ou teve campo removido. Mudanças de comportamento a conhecer:

- Erros de framework/401/403 agora seguem `{code,message}` (antes: corpo vazio em alguns 401/403 e `request_error`).
- Leituras (`GET channels|contacts|groups|printers|messages`) passaram a exigir a permissão de leitura; tokens **técnicos** (client_credentials do tenant)
  mantêm leitura implícita, então integrações existentes não quebram. Tokens de integração precisam do scope.
- `GET /api/v1/audit-events` exige `audit:read` (tokens técnicos e papéis VIEWER+ mantêm acesso); o parâmetro `limit` continua aceito (máx. 100; antes 250).
- Gerenciar integrações/callbacks/usuários exige um humano com o papel adequado; `POST /api/v1/callbacks` continua aceitando o token técnico com `callbacks:manage`.
- A chave de idempotência de mensagens passou a ser **por tenant** (antes era global e podia colidir entre tenants).
- Rate limits novos podem devolver `429` em uso abusivo (limites configuráveis).

## Depreciação

Anunciar no CHANGELOG, responder com `Deprecation: true` e `Sunset: <data>`, documentar no OpenAPI (`deprecated: true`) e manter ≥ 6 meses.
