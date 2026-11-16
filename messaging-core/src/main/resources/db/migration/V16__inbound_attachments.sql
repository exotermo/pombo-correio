-- Images received with an inbound message (WhatsApp photos). Only written for contacts the tenant has allowed: a blocked
-- contact's media never reaches the database (the message row itself is kept for audit, as before).
CREATE TABLE inbound_attachments (
    id                 BIGSERIAL PRIMARY KEY,
    inbound_message_id UUID NOT NULL REFERENCES inbound_messages(id) ON DELETE CASCADE,
    position           INT  NOT NULL,
    filename           TEXT NOT NULL,
    content_type       TEXT NOT NULL,
    size_bytes         INT  NOT NULL,
    data               BYTEA NOT NULL,
    UNIQUE (inbound_message_id, position)
);
