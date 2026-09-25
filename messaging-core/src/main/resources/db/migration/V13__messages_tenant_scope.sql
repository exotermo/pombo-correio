-- Fase 4: outbound idempotency keys were globally unique (one tenant's key could collide with, or
-- reveal, another tenant's message). Scope them per tenant and record which integration sent what.
ALTER TABLE outbound_messages
    ADD COLUMN tenant_id UUID REFERENCES tenants(id),
    ADD COLUMN integration_id UUID;
UPDATE outbound_messages m SET tenant_id = c.tenant_id FROM conversations c WHERE c.id = m.conversation_id;
ALTER TABLE outbound_messages ALTER COLUMN tenant_id SET NOT NULL;

DROP INDEX idx_outbound_messages_client_message_id;
CREATE UNIQUE INDEX outbound_messages_tenant_client_id_uk ON outbound_messages (tenant_id, client_message_id) WHERE client_message_id IS NOT NULL;
CREATE INDEX outbound_messages_tenant_created_idx ON outbound_messages (tenant_id, created_at DESC);
CREATE INDEX conversations_tenant_idx ON conversations (tenant_id);
CREATE INDEX inbound_messages_received_idx ON inbound_messages (conversation_id, received_at DESC);
