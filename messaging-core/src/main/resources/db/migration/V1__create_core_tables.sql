CREATE TABLE tenants (
    id UUID PRIMARY KEY,
    name VARCHAR(200) NOT NULL,
    client_id VARCHAR(100) NOT NULL UNIQUE,
    client_secret_hash VARCHAR(255) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE channel_identities (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL REFERENCES tenants(id),
    channel_type VARCHAR(32) NOT NULL,
    external_ref VARCHAR(255),
    status VARCHAR(32) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    paired_at TIMESTAMPTZ,
    version BIGINT NOT NULL DEFAULT 0
);
CREATE INDEX channel_identities_tenant_id_idx ON channel_identities(tenant_id);

CREATE TABLE contacts (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL REFERENCES tenants(id),
    channel_type VARCHAR(32) NOT NULL,
    external_id VARCHAR(255) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL
);
CREATE UNIQUE INDEX contacts_tenant_channel_external_uk ON contacts(tenant_id, channel_type, external_id);

CREATE TABLE conversations (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL REFERENCES tenants(id),
    channel_identity_id UUID NOT NULL REFERENCES channel_identities(id),
    contact_id UUID NOT NULL REFERENCES contacts(id),
    status VARCHAR(32) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL
);
CREATE UNIQUE INDEX conversations_channel_contact_uk ON conversations(channel_identity_id, contact_id);

CREATE TABLE inbound_messages (
    id UUID PRIMARY KEY,
    conversation_id UUID NOT NULL REFERENCES conversations(id),
    external_message_id VARCHAR(255) NOT NULL,
    content TEXT NOT NULL,
    received_at TIMESTAMPTZ NOT NULL
);
CREATE UNIQUE INDEX inbound_messages_conversation_external_uk ON inbound_messages(conversation_id, external_message_id);

CREATE TABLE outbound_messages (
    id UUID PRIMARY KEY,
    conversation_id UUID NOT NULL REFERENCES conversations(id),
    content TEXT NOT NULL,
    status VARCHAR(32) NOT NULL,
    external_message_id VARCHAR(255),
    created_at TIMESTAMPTZ NOT NULL,
    sent_at TIMESTAMPTZ,
    version BIGINT NOT NULL DEFAULT 0
);
CREATE INDEX outbound_messages_conversation_id_idx ON outbound_messages(conversation_id);

-- Mirrors execution_jobs from the Hermes etapa 6.5 rewrite (ADR-013 there): a durable outbound
-- delivery queue, separate from outbound_messages (which stays the audit/result record). id ==
-- outbound_message_id on purpose (see OutboundJob.java).
CREATE TABLE outbound_jobs (
    id UUID PRIMARY KEY,
    outbound_message_id UUID NOT NULL REFERENCES outbound_messages(id),
    status VARCHAR(32) NOT NULL,
    priority SMALLINT NOT NULL DEFAULT 0,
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
CREATE UNIQUE INDEX outbound_jobs_outbound_message_id_uk ON outbound_jobs(outbound_message_id);
CREATE INDEX outbound_jobs_claimable_idx ON outbound_jobs (available_at) WHERE status IN ('PENDING','RETRY');
CREATE INDEX outbound_jobs_lease_idx ON outbound_jobs (lease_expires_at) WHERE status IN ('CLAIMED','RUNNING');

CREATE TABLE callback_subscriptions (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL REFERENCES tenants(id),
    url VARCHAR(500) NOT NULL,
    secret VARCHAR(255) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX callback_subscriptions_tenant_id_idx ON callback_subscriptions(tenant_id);
