CREATE TABLE network_printers (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL REFERENCES tenants(id),
    name VARCHAR(120) NOT NULL,
    ipp_uri VARCHAR(512) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (tenant_id,name)
);
CREATE INDEX network_printers_tenant_idx ON network_printers(tenant_id);
