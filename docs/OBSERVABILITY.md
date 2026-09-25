# Observabilidade

## Logs estruturados

JSON em stdout (Spring Boot `logstash`), controlado por `MESSAGING_LOG_FORMAT` (vazio = texto para desenvolvimento). Campos por linha de acesso:

| Campo | Origem |
| --- | --- |
| `timestamp`, `level`, `service` (`messaging-core`), `message`, `logger_name` | logging |
| `request_id` | `X-Request-Id` (propagado/gerado) |
| `tenant_id`, `integration_id` | JWT verificado |
| `trace_id`, `span_id` | tracing W3C (`traceparent`) |
| `endpoint` | `MÉTODO /rota/{template}` (sem IDs) |
| `status`, `duration_ms` | resposta |
| `error_code` | `code` do erro `{code,message}` |

Nunca entram: headers, query string, corpos, segredos, tokens ou texto de mensagens. Exemplo:

```json
{"timestamp":"2026-09-24T17:10:30.947-03:00","level":"INFO","service":"messaging-core","message":"request completed","logger_name":"http.access",
 "request_id":"ab6f…","tenant_id":"da58…","integration_id":"44ea…","trace_id":"0f4a…","endpoint":"POST /api/v1/messages","status":"202","duration_ms":"31"}
```

## Métricas (Micrometer → Prometheus)

`GET /actuator/prometheus` com `Authorization: Bearer $MESSAGING_METRICS_TOKEN` (sem token configurado o endpoint responde 404). Todas as séries levam `service="messaging-core"`.
Rótulos são de **baixa cardinalidade** (nunca tenant, integração, client_id ou paths com id).

| Métrica | Rótulos | Significado |
| --- | --- | --- |
| `http_requests_total` | `method, endpoint, status` | Requisições por rota (template) |
| `http_request_duration_seconds` (histograma) | `method, endpoint, outcome` | Latência |
| `oauth_token_issued_total` | `token_use` | Tokens emitidos (`technical`/`integration`) |
| `oauth_token_failed_total` | `reason` | `unknown_client`, `bad_secret`, `integration_inactive` |
| `webhook_deliveries_total` | `status` | `success`, `dead` |
| `webhook_delivery_failures_total` | `reason` | `http_error`, `timeout`, `network_error`, `blocked` |
| `webhook_retry_total` | `kind` | Retries agendados |
| `messages_received_total` | `channel` | Mensagens novas recebidas |
| `messages_sent_total` / `messages_failed_total` | `channel` | Envios concluídos / falhos definitivos |
| `integration_heartbeat_total` | `result` | Heartbeats |
| `channel_status_changes_total` | `channel, status` | Transições de canal |
| `rate_limit_rejections_total` | `scope` | `ip, tenant, integration, client_id, endpoint, channel, conversation` |
| `webhook_queue_depth`, `webhook_queue_oldest_age_seconds` | — | Fila de entregas / atraso |
| `rate_limiter_degraded` | — | 1 = Redis fora, limites só por instância |
| `worker_last_tick_age_seconds` | `worker` | Segundos desde o último ciclo (`outbound`, `callback`, `telegram`, `email`) |

Além das métricas de JVM/Tomcat/Hikari padrão do Micrometer. As séries de negócio existem com valor 0 desde o primeiro scrape.

Scrape (Prometheus):

```yaml
scrape_configs:
  - job_name: messaging-core
    metrics_path: /actuator/prometheus
    authorization: { type: Bearer, credentials_file: /etc/prometheus/messager-metrics.token }
    static_configs: [{ targets: ["messaging-core:8090"] }]
```

Alertas sugeridos: `docs/prometheus/messager-alerts.yml`. Painel Grafana: importar `docs/grafana/messager-overview.json` (datasource Prometheus).

## Health

| Endpoint | Uso | Conteúdo |
| --- | --- | --- |
| `/actuator/health/liveness` | processo vivo | `{"status":"UP"}` |
| `/actuator/health/readiness` | pronto para tráfego (compose/Kubernetes) | `readinessState + db + workers + migrations` |
| `/actuator/health` | composto | somente `status` (sem componentes) |
| `GET /api/v1/system/health` (humano, `system:read`) | dashboard “Saúde da operação” | status da plataforma por componente + números **do tenant** |

Verificações: `db` (Postgres), `workers` (outbound/callback com heartbeat; **DOWN** se parados > 90 s), `migrations` (Flyway: DOWN se houver pendências),
`callbackQueue` (fila e atraso), `rateLimiter` (backend redis/memória), `adapters` (canais registrados + sidecar WhatsApp), `encryption` (chave AES configurada e webhooks em plaintext).
Condições **degradadas mas servindo** (Redis fora, sidecar fora, plaintext) ficam `UP` com detalhe `degraded`, aparecem no dashboard e nas métricas — não derrubam o container. O health de e-mail do Spring está desligado (SMTP é opcional).

## Tracing (OpenTelemetry)

`micrometer-tracing-bridge-otel` cria spans por requisição e propaga `traceparent` (W3C); `trace_id` aparece nos logs. A exportação é **opt-in**:

```bash
MESSAGING_TRACING_SAMPLING=0.1                       # 0.0 = não exporta (padrão)
OTEL_EXPORTER_OTLP_TRACES_ENDPOINT=http://otel-collector:4318/v1/traces
```

## Grafana — painéis recomendados (já no JSON importável)

1. **Taxa e erros HTTP**: `sum by (status) (rate(http_requests_total[5m]))`; 5xx: `sum(rate(http_requests_total{status=~"5.."}[5m]))`.
2. **Latência p95 por rota**: `histogram_quantile(0.95, sum by (le, endpoint) (rate(http_request_duration_seconds_bucket[5m])))`.
3. **Tokens**: emitidos vs. falhos (`oauth_token_*`), picos de `bad_secret` = tentativa de força bruta.
4. **Webhooks**: `rate(webhook_deliveries_total[5m])`, falhas por motivo, retries, `webhook_queue_depth` e `webhook_queue_oldest_age_seconds`.
5. **Mensagens**: recebidas/enviadas/falhas por canal.
6. **Abuso**: `rate_limit_rejections_total` por escopo.
7. **Saúde**: `rate_limiter_degraded`, `worker_last_tick_age_seconds`, conexões Hikari, heap JVM.

## Runbook rápido

| Sintoma | Onde olhar | Ação |
| --- | --- | --- |
| Webhooks acumulando | `webhook_queue_oldest_age_seconds`, dashboard *Falhas e retries* | Verificar destino; *Retomar* + *Reenviar falhas* |
| `429` em massa | `rate_limit_rejections_total{scope}` | Ajustar `MESSAGING_RATE_LIMIT_*` ou bloquear o abusador |
| Tokens falhando | `oauth_token_failed_total{reason}` | `integration_inactive` = integração desativada; `bad_secret` = secret antigo após rotação |
| Readiness DOWN | `/api/v1/system/health` + logs por `request_id` | `workers` = reiniciar instância; `migrations` = migration pendente/falha |
| Correlacionar erro de cliente | `X-Request-Id` da resposta | Filtrar logs e auditoria (`requestId`) |
