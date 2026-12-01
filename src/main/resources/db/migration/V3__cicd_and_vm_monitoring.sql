ALTER TABLE remote_environments ADD COLUMN jump_env_id TEXT;

CREATE TABLE IF NOT EXISTS jenkins_connections (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL UNIQUE,
    base_url TEXT NOT NULL,
    username TEXT NOT NULL,
    encrypted_token TEXT NOT NULL,
    insecure_tls INTEGER NOT NULL DEFAULT 0,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS deploy_monitors (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL UNIQUE,
    jenkins_connection_id TEXT NOT NULL,
    job_name TEXT NOT NULL,
    environment_id TEXT,
    service_name TEXT,
    health_url TEXT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);
