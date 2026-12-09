CREATE TABLE callback_access_credentials (
  callback_id UUID PRIMARY KEY REFERENCES callback_subscriptions(id) ON DELETE CASCADE,
  bound_url TEXT NOT NULL,
  client_id_encrypted BYTEA NOT NULL,
  client_secret_encrypted BYTEA NOT NULL,
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
