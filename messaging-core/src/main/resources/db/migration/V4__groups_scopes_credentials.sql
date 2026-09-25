CREATE TABLE groups (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL REFERENCES tenants(id),
    name VARCHAR(200) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, name),
    UNIQUE (id, tenant_id)
);

CREATE TABLE group_members (
    group_id UUID NOT NULL REFERENCES groups(id) ON DELETE CASCADE,
    contact_id UUID NOT NULL REFERENCES contacts(id) ON DELETE CASCADE,
    PRIMARY KEY (group_id, contact_id)
);
CREATE INDEX group_members_contact_id_idx ON group_members(contact_id);

CREATE TABLE contact_scopes (
    contact_id UUID NOT NULL REFERENCES contacts(id) ON DELETE CASCADE,
    scope VARCHAR(40) NOT NULL,
    PRIMARY KEY (contact_id, scope),
    CONSTRAINT contact_scopes_known CHECK (scope IN ('AUTOMATION_INBOUND', 'AUTOMATION_OUTBOUND', 'BROADCAST'))
);
-- Existing allowlist grants retain inbound callback behavior after migration.
INSERT INTO contact_scopes (contact_id, scope)
SELECT id, 'AUTOMATION_INBOUND' FROM contacts WHERE allowed = true;

CREATE TABLE channel_credentials (
    channel_identity_id UUID PRIMARY KEY REFERENCES channel_identities(id) ON DELETE CASCADE,
    config_encrypted BYTEA NOT NULL,
    key_version SMALLINT NOT NULL DEFAULT 1,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE telegram_poll_offsets (
    channel_identity_id UUID PRIMARY KEY REFERENCES channel_identities(id) ON DELETE CASCADE,
    next_update_id BIGINT NOT NULL DEFAULT 0
);
