CREATE TABLE IF NOT EXISTS users (
    id TEXT PRIMARY KEY,
    username TEXT NOT NULL UNIQUE,
    email TEXT UNIQUE,
    password_hash TEXT NOT NULL,
    role TEXT NOT NULL DEFAULT 'USER',
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS user_settings (
    user_id TEXT PRIMARY KEY,
    metrics_interval_seconds INTEGER NOT NULL DEFAULT 2,
    metrics_history_size INTEGER NOT NULL DEFAULT 60,
    default_log_tail INTEGER NOT NULL DEFAULT 200,
    docker_command_timeout_seconds INTEGER NOT NULL DEFAULT 15,
    docker_cli_path TEXT NOT NULL DEFAULT 'docker',
    theme TEXT NOT NULL DEFAULT 'dark',
    updated_at TEXT NOT NULL
);

ALTER TABLE audit_logs ADD COLUMN user_id TEXT;

-- Recreate tenant-scoped tables so UNIQUE constraint is (user_id, name) instead of global name
CREATE TABLE remote_environments_new (
    id TEXT PRIMARY KEY,
    user_id TEXT,
    name TEXT NOT NULL,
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
    jump_env_id TEXT,
    pinned_services TEXT,
    health_check_url TEXT,
    custom_log_paths TEXT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    UNIQUE(user_id, name)
);
INSERT INTO remote_environments_new (
    id, user_id, name, type, host, port, username, auth_type, key_path,
    encrypted_secret, encrypted_passphrase, host_fingerprint, docker_enabled,
    jump_env_id, pinned_services, health_check_url, custom_log_paths, created_at, updated_at
)
SELECT
    id, NULL, name, type, host, port, username, auth_type, key_path,
    encrypted_secret, encrypted_passphrase, host_fingerprint, docker_enabled,
    jump_env_id, pinned_services, health_check_url, custom_log_paths, created_at, updated_at
FROM remote_environments;
DROP TABLE remote_environments;
ALTER TABLE remote_environments_new RENAME TO remote_environments;
CREATE INDEX IF NOT EXISTS idx_remote_environments_user ON remote_environments (user_id);

CREATE TABLE jenkins_connections_new (
    id TEXT PRIMARY KEY,
    user_id TEXT,
    name TEXT NOT NULL,
    base_url TEXT NOT NULL,
    username TEXT NOT NULL,
    encrypted_token TEXT NOT NULL,
    insecure_tls INTEGER NOT NULL DEFAULT 0,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    UNIQUE(user_id, name)
);
INSERT INTO jenkins_connections_new (id, user_id, name, base_url, username, encrypted_token, insecure_tls, created_at, updated_at)
SELECT id, NULL, name, base_url, username, encrypted_token, insecure_tls, created_at, updated_at FROM jenkins_connections;
DROP TABLE jenkins_connections;
ALTER TABLE jenkins_connections_new RENAME TO jenkins_connections;
CREATE INDEX IF NOT EXISTS idx_jenkins_connections_user ON jenkins_connections (user_id);

CREATE TABLE deploy_monitors_new (
    id TEXT PRIMARY KEY,
    user_id TEXT,
    name TEXT NOT NULL,
    jenkins_connection_id TEXT NOT NULL,
    job_name TEXT NOT NULL,
    environment_id TEXT,
    service_name TEXT,
    health_url TEXT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    UNIQUE(user_id, name)
);
INSERT INTO deploy_monitors_new (id, user_id, name, jenkins_connection_id, job_name, environment_id, service_name, health_url, created_at, updated_at)
SELECT id, NULL, name, jenkins_connection_id, job_name, environment_id, service_name, health_url, created_at, updated_at FROM deploy_monitors;
DROP TABLE deploy_monitors;
ALTER TABLE deploy_monitors_new RENAME TO deploy_monitors;
CREATE INDEX IF NOT EXISTS idx_deploy_monitors_user ON deploy_monitors (user_id);

CREATE TABLE argocd_connections_new (
    id TEXT PRIMARY KEY,
    user_id TEXT,
    name TEXT NOT NULL,
    base_url TEXT NOT NULL,
    encrypted_token TEXT NOT NULL,
    insecure_tls INTEGER NOT NULL DEFAULT 0,
    auth_type TEXT NOT NULL DEFAULT 'TOKEN',
    username TEXT,
    encrypted_password TEXT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    UNIQUE(user_id, name)
);
INSERT INTO argocd_connections_new (id, user_id, name, base_url, encrypted_token, insecure_tls, auth_type, username, encrypted_password, created_at, updated_at)
SELECT id, NULL, name, base_url, encrypted_token, insecure_tls, auth_type, username, encrypted_password, created_at, updated_at FROM argocd_connections;
DROP TABLE argocd_connections;
ALTER TABLE argocd_connections_new RENAME TO argocd_connections;
CREATE INDEX IF NOT EXISTS idx_argocd_connections_user ON argocd_connections (user_id);

CREATE TABLE cloud_connections_new (
    id TEXT PRIMARY KEY,
    user_id TEXT,
    name TEXT NOT NULL,
    provider TEXT NOT NULL,
    layer TEXT NOT NULL,
    base_url TEXT NOT NULL,
    project_ref TEXT,
    api_token_encrypted TEXT NOT NULL,
    health_check_url TEXT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    UNIQUE(user_id, name)
);
INSERT INTO cloud_connections_new (id, user_id, name, provider, layer, base_url, project_ref, api_token_encrypted, health_check_url, created_at, updated_at)
SELECT id, NULL, name, provider, layer, base_url, project_ref, api_token_encrypted, health_check_url, created_at, updated_at FROM cloud_connections;
DROP TABLE cloud_connections;
ALTER TABLE cloud_connections_new RENAME TO cloud_connections;
CREATE INDEX IF NOT EXISTS idx_cloud_connections_user ON cloud_connections (user_id);
