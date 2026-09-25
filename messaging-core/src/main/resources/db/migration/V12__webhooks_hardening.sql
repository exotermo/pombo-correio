-- Fase 3/4: production-grade webhooks. Legacy subscriptions keep contract_version=1
-- (body-only HMAC + "inbound_message" payload) so existing receivers such as
-- hermes-messaging-bridge keep working until they opt in to contract_version=2.
ALTER TABLE callback_subscriptions
    ALTER COLUMN secret DROP NOT NULL,
    ADD COLUMN secret_encrypted BYTEA,
    ADD COLUMN integration_id UUID REFERENCES integrations(id),
    ADD COLUMN description VARCHAR(200) NOT NULL DEFAULT '',
    ADD COLUMN status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    ADD COLUMN contract_version INT NOT NULL DEFAULT 1,
    ADD COLUMN consecutive_failures INT NOT NULL DEFAULT 0,
    ADD COLUMN paused_reason VARCHAR(100),
    ADD COLUMN paused_at TIMESTAMPTZ,
    ADD COLUMN updated_at TIMESTAMPTZ NOT NULL DEFAULT now();
ALTER TABLE callback_subscriptions
    ADD CONSTRAINT callback_subscriptions_status_chk CHECK (status IN ('ACTIVE', 'PAUSED')),
    ADD CONSTRAINT callback_subscriptions_contract_chk CHECK (contract_version IN (1, 2)),
    ADD CONSTRAINT callback_subscriptions_secret_chk CHECK (secret IS NOT NULL OR secret_encrypted IS NOT NULL);
CREATE INDEX callback_subscriptions_integration_idx ON callback_subscriptions (integration_id) WHERE integration_id IS NOT NULL;

-- Durable, append-only record of every event before it fans out to subscriptions.
CREATE TABLE domain_events (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL REFERENCES tenants(id),
    event_type VARCHAR(64) NOT NULL,
    payload TEXT NOT NULL,
    request_id VARCHAR(64),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX domain_events_tenant_created_idx ON domain_events (tenant_id, created_at DESC);

ALTER TABLE callback_deliveries
    ADD COLUMN event_id UUID REFERENCES domain_events(id),
    ADD COLUMN request_id VARCHAR(64),
    ADD COLUMN last_status_code INT,
    ADD COLUMN delivered_at TIMESTAMPTZ,
    ADD COLUMN dead_at TIMESTAMPTZ;
CREATE UNIQUE INDEX callback_deliveries_subscription_event_uk ON callback_deliveries (callback_subscription_id, event_id) WHERE event_id IS NOT NULL;
CREATE INDEX callback_deliveries_subscription_created_idx ON callback_deliveries (callback_subscription_id, created_at DESC);
CREATE INDEX callback_deliveries_status_idx ON callback_deliveries (status, created_at DESC);

-- One row per HTTP attempt: the delivery history shown to operators. Never stores bodies or URLs with secrets.
CREATE TABLE callback_delivery_attempts (
    id UUID PRIMARY KEY,
    delivery_id UUID NOT NULL REFERENCES callback_deliveries(id) ON DELETE CASCADE,
    attempt_no INT NOT NULL,
    started_at TIMESTAMPTZ NOT NULL,
    duration_ms INT NOT NULL,
    outcome VARCHAR(16) NOT NULL CHECK (outcome IN ('SUCCESS', 'HTTP_ERROR', 'TIMEOUT', 'NETWORK_ERROR', 'BLOCKED')),
    http_status INT,
    error VARCHAR(500),
    request_id VARCHAR(64)
);
CREATE INDEX callback_delivery_attempts_delivery_idx ON callback_delivery_attempts (delivery_id, attempt_no);
