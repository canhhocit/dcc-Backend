CREATE TABLE IF NOT EXISTS cloud_connections (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL UNIQUE,
    provider TEXT NOT NULL,
    layer TEXT NOT NULL,
    base_url TEXT NOT NULL,
    project_ref TEXT,
    api_token_encrypted TEXT NOT NULL,
    health_check_url TEXT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);
