CREATE TABLE integrations (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL REFERENCES tenants(id),
    slug VARCHAR(100) NOT NULL,
    name VARCHAR(200) NOT NULL,
    description VARCHAR(2000) NOT NULL DEFAULT '',
    integration_type VARCHAR(32) NOT NULL,
    icon_key VARCHAR(100),
    homepage_url VARCHAR(500),
    webhook_url VARCHAR(500),
    status VARCHAR(32) NOT NULL,
    client_id VARCHAR(150) NOT NULL UNIQUE,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    last_seen_at TIMESTAMPTZ,
    disabled_at TIMESTAMPTZ
);
CREATE UNIQUE INDEX integrations_tenant_slug_uk ON integrations(tenant_id, slug);
CREATE INDEX integrations_tenant_idx ON integrations(tenant_id);

CREATE TABLE integration_scopes (
    integration_id UUID NOT NULL REFERENCES integrations(id) ON DELETE CASCADE,
    scope VARCHAR(100) NOT NULL,
    PRIMARY KEY (integration_id, scope)
);

CREATE TABLE integration_credentials (
    integration_id UUID PRIMARY KEY REFERENCES integrations(id) ON DELETE CASCADE,
    client_secret_hash VARCHAR(255) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    rotated_at TIMESTAMPTZ
);

CREATE TABLE integration_events (
    id UUID PRIMARY KEY,
    integration_id UUID NOT NULL REFERENCES integrations(id) ON DELETE CASCADE,
    event_type VARCHAR(100) NOT NULL,
    result VARCHAR(32) NOT NULL,
    details VARCHAR(1000) NOT NULL DEFAULT '',
    request_id VARCHAR(100),
    created_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX integration_events_integration_created_idx ON integration_events(integration_id, created_at DESC);
