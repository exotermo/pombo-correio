-- Optional rich parts of an outbound message: e-mail subject + HTML body, and file attachments (e-mail attachments,
-- WhatsApp documents). Separate from outbound_messages so the plain-text path is unchanged; rows only exist when used.
CREATE TABLE outbound_message_rich (
    outbound_message_id UUID PRIMARY KEY REFERENCES outbound_messages(id) ON DELETE CASCADE,
    subject      TEXT,
    html_content TEXT,
    rich_hash    TEXT NOT NULL
);

CREATE TABLE outbound_attachments (
    id                  BIGSERIAL PRIMARY KEY,
    outbound_message_id UUID NOT NULL REFERENCES outbound_messages(id) ON DELETE CASCADE,
    position            INT  NOT NULL,
    filename            TEXT NOT NULL,
    content_type        TEXT NOT NULL,
    size_bytes          INT  NOT NULL,
    data                BYTEA NOT NULL,
    UNIQUE (outbound_message_id, position)
);
