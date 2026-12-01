CREATE TABLE IF NOT EXISTS app_settings (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    metrics_interval_seconds INTEGER NOT NULL DEFAULT 2,
    metrics_history_size INTEGER NOT NULL DEFAULT 60,
    default_log_tail INTEGER NOT NULL DEFAULT 200,
    docker_command_timeout_seconds INTEGER NOT NULL DEFAULT 15,
    docker_cli_path TEXT NOT NULL DEFAULT 'docker',
    theme TEXT NOT NULL DEFAULT 'dark',
    updated_at TEXT NOT NULL
);

INSERT OR IGNORE INTO app_settings (
    id,
    metrics_interval_seconds,
    metrics_history_size,
    default_log_tail,
    docker_command_timeout_seconds,
    docker_cli_path,
    theme,
    updated_at
) VALUES (
    1,
    2,
    60,
    200,
    15,
    'docker',
    'dark',
    '2026-01-01T00:00:00Z'
);

CREATE TABLE IF NOT EXISTS audit_logs (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    timestamp TEXT NOT NULL,
    action TEXT NOT NULL,
    target_type TEXT NOT NULL,
    target_id TEXT,
    status TEXT NOT NULL,
    message TEXT
);

CREATE INDEX IF NOT EXISTS idx_audit_logs_timestamp ON audit_logs (timestamp DESC);
CREATE INDEX IF NOT EXISTS idx_audit_logs_action ON audit_logs (action);
CREATE INDEX IF NOT EXISTS idx_audit_logs_status ON audit_logs (status);
