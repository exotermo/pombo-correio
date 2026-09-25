-- Durable callback delivery queue (etapa W9) — same shape as outbound_jobs (etapa 6.5 /
-- ADR-013 pattern from the Hermes repo): Postgres is the source of truth, a worker claims
-- rows atomically, failed deliveries get retried with backoff instead of being fire-and-forget.
CREATE TABLE callback_deliveries (
    id UUID PRIMARY KEY,
    callback_subscription_id UUID NOT NULL REFERENCES callback_subscriptions(id),
    event_type VARCHAR(50) NOT NULL,
    payload TEXT NOT NULL,
    status VARCHAR(32) NOT NULL,
    attempt INT NOT NULL DEFAULT 0,
    max_attempts INT NOT NULL DEFAULT 5,
    available_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    claimed_by VARCHAR(100),
    claimed_at TIMESTAMPTZ,
    lease_expires_at TIMESTAMPTZ,
    last_error VARCHAR(1000),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    version BIGINT NOT NULL DEFAULT 0
);
CREATE INDEX callback_deliveries_claimable_idx ON callback_deliveries (available_at) WHERE status IN ('PENDING','RETRY');
CREATE INDEX callback_deliveries_lease_idx ON callback_deliveries (lease_expires_at) WHERE status IN ('CLAIMED','RUNNING');
CREATE INDEX callback_deliveries_subscription_id_idx ON callback_deliveries(callback_subscription_id);
