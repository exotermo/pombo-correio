-- Fase 6: RBAC roles and server-side sessions (revocable, listable) for the human dashboard.
DO $$
DECLARE constraint_name text;
BEGIN
    FOR constraint_name IN
        SELECT conname FROM pg_constraint
         WHERE conrelid = 'dashboard_users'::regclass AND contype = 'c' AND pg_get_constraintdef(oid) LIKE '%role%'
    LOOP
        EXECUTE format('ALTER TABLE dashboard_users DROP CONSTRAINT %I', constraint_name);
    END LOOP;
END $$;
ALTER TABLE dashboard_users ADD CONSTRAINT dashboard_users_role_chk CHECK (role IN ('OWNER', 'ADMIN', 'OPERATOR', 'VIEWER', 'BILLING'));
ALTER TABLE dashboard_users ADD COLUMN last_login_at TIMESTAMPTZ;

CREATE TABLE dashboard_sessions (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES dashboard_users(id) ON DELETE CASCADE,
    tenant_id UUID NOT NULL REFERENCES tenants(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_seen_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at TIMESTAMPTZ NOT NULL,
    revoked_at TIMESTAMPTZ,
    revoked_reason VARCHAR(64),
    ip_address VARCHAR(64),
    user_agent VARCHAR(200)
);
CREATE INDEX dashboard_sessions_tenant_idx ON dashboard_sessions (tenant_id, created_at DESC);
CREATE INDEX dashboard_sessions_user_idx ON dashboard_sessions (user_id) WHERE revoked_at IS NULL;

-- Refresh tokens belong to a session; rotating one keeps the session id (and revoking the session kills the chain).
ALTER TABLE dashboard_auth_tokens ADD COLUMN session_id UUID REFERENCES dashboard_sessions(id) ON DELETE CASCADE;
