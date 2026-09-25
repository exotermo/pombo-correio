CREATE TABLE email_poll_offsets (
    channel_identity_id UUID PRIMARY KEY REFERENCES channel_identities(id) ON DELETE CASCADE,
    uid_validity BIGINT NOT NULL,
    last_uid BIGINT NOT NULL DEFAULT 0,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
