CREATE TABLE dashboard_users (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL REFERENCES tenants(id),
    email VARCHAR(320) NOT NULL,
    password_hash VARCHAR(255),
    role VARCHAR(20) NOT NULL CHECK (role IN ('ADMIN', 'VIEWER')),
    status VARCHAR(20) NOT NULL CHECK (status IN ('INVITED', 'ACTIVE', 'DISABLED')),
    totp_secret_encrypted BYTEA,
    totp_enabled BOOLEAN NOT NULL DEFAULT false,
    totp_last_counter BIGINT,
    failed_logins INT NOT NULL DEFAULT 0,
    locked_until TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX dashboard_users_email_uk ON dashboard_users (lower(email));
CREATE INDEX dashboard_users_tenant_idx ON dashboard_users (tenant_id);

CREATE TABLE dashboard_auth_tokens (
    token_hash BYTEA PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES dashboard_users(id) ON DELETE CASCADE,
    purpose VARCHAR(20) NOT NULL CHECK (purpose IN ('INVITE', 'RESET', 'CHALLENGE', 'REFRESH')),
    expires_at TIMESTAMPTZ NOT NULL,
    consumed_at TIMESTAMPTZ,
    attempts INT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX dashboard_auth_tokens_user_idx ON dashboard_auth_tokens (user_id, purpose);
CREATE INDEX dashboard_auth_tokens_expiry_idx ON dashboard_auth_tokens (expires_at);

CREATE TABLE dashboard_recovery_codes (
    user_id UUID NOT NULL REFERENCES dashboard_users(id) ON DELETE CASCADE,
    code_hash BYTEA NOT NULL,
    consumed_at TIMESTAMPTZ,
    PRIMARY KEY (user_id, code_hash)
);

CREATE TABLE dashboard_auth_rate_limits (
    key_hash BYTEA PRIMARY KEY,
    attempts INT NOT NULL,
    window_start TIMESTAMPTZ NOT NULL
);
