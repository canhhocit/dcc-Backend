CREATE TABLE IF NOT EXISTS remote_environments (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL UNIQUE,
    type TEXT NOT NULL DEFAULT 'SSH_LINUX',
    host TEXT NOT NULL,
    port INTEGER NOT NULL DEFAULT 22,
    username TEXT NOT NULL,
    auth_type TEXT NOT NULL,
    key_path TEXT,
    encrypted_secret TEXT,
    encrypted_passphrase TEXT,
    host_fingerprint TEXT,
    docker_enabled INTEGER NOT NULL DEFAULT 1,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_remote_environments_name ON remote_environments (name);
