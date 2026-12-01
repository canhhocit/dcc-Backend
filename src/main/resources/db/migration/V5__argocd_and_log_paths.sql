ALTER TABLE remote_environments ADD COLUMN custom_log_paths TEXT;

CREATE TABLE IF NOT EXISTS argocd_connections (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL UNIQUE,
    base_url TEXT NOT NULL,
    encrypted_token TEXT NOT NULL,
    insecure_tls INTEGER NOT NULL DEFAULT 0,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);
