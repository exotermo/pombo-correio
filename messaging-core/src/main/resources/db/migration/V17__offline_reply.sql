-- When an integration's callback cannot be delivered (the consumer is restarting or down), the core can answer the person
-- itself with a short text set per integration: once on the first failure (rate-limited per contact) and once when the
-- delivery is given up. NULL = off (default). Also: inbound_messages.sent_at = the channel's own "sent at" timestamp, so a
-- consumer can tell a message that waited (sidecar or consumer was down) from a fresh one.
ALTER TABLE integrations
    ADD COLUMN offline_reply_text TEXT,
    ADD COLUMN dead_reply_text    TEXT;

CREATE TABLE callback_offline_notices (
    integration_id      UUID        NOT NULL REFERENCES integrations(id) ON DELETE CASCADE,
    contact_external_id VARCHAR(255) NOT NULL,
    last_sent_at        TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (integration_id, contact_external_id)
);

ALTER TABLE inbound_messages ADD COLUMN sent_at TIMESTAMPTZ;
