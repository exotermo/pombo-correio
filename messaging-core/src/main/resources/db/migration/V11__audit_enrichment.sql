-- SaaS hardening (fase 1): audit events carry who/where/outcome and become physically append-only.
ALTER TABLE audit_events
    ADD COLUMN integration_id UUID,
    ADD COLUMN result VARCHAR(16) NOT NULL DEFAULT 'SUCCESS',
    ADD COLUMN request_id VARCHAR(64),
    ADD COLUMN ip_address VARCHAR(64),
    ADD COLUMN error VARCHAR(500);

ALTER TABLE audit_events ADD CONSTRAINT audit_events_result_chk CHECK (result IN ('SUCCESS', 'FAILURE', 'DENIED'));

CREATE INDEX audit_events_tenant_action_idx ON audit_events (tenant_id, action, created_at DESC);
CREATE INDEX audit_events_tenant_integration_idx ON audit_events (tenant_id, integration_id, created_at DESC) WHERE integration_id IS NOT NULL;
CREATE INDEX audit_events_tenant_request_idx ON audit_events (tenant_id, request_id) WHERE request_id IS NOT NULL;

CREATE FUNCTION audit_events_reject_mutation() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'audit_events is append-only';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER audit_events_append_only
    BEFORE UPDATE OR DELETE ON audit_events
    FOR EACH ROW EXECUTE FUNCTION audit_events_reject_mutation();
