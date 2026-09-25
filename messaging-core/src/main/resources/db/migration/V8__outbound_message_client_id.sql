-- Fase F (hermes e renato repo): lets a caller pass an idempotency key on send, so a retried
-- POST /api/v1/messages after a crash between "accepted" and "caller recorded success" resolves
-- to the same OutboundMessage instead of sending a duplicate. NULL for existing/unkeyed callers.
ALTER TABLE messaging_core.outbound_messages ADD COLUMN client_message_id TEXT;
CREATE UNIQUE INDEX idx_outbound_messages_client_message_id
    ON messaging_core.outbound_messages (client_message_id)
    WHERE client_message_id IS NOT NULL;
