# DevOps Control Center — Backend (`dcc-backend`)

Local-first REST and Server-Sent Events (SSE) backend for the **DevOps Control Center (DCC)** MVP. Designed to run as a lightweight, self-contained desktop service on Windows (`127.0.0.1:8080`) with zero external infrastructure dependencies.

## Overview

- **System Monitoring (Phase 1)**: Real-time host telemetry (CPU, memory, disk volumes, network throughput, host info) collected via [OSHI](https://github.com/oshi/oshi), stored in a bounded thread-safe in-memory ring buffer (never persisted to SQLite), and streamed over SSE.
- **Docker Management (Phase 2)**: Container lifecycle (`start`, `stop`, `restart`), live container stats, container inspection (redacting environment variable values to `envKeys` only), and image listing/pulling/removal via strictly allow-listed `ProcessBuilder` CLI invocations. Degrades gracefully when Docker Desktop / Docker Engine is stopped.
- **Centralized Log Viewer (Phase 3)**: Snapshot tail fetch and live SSE log streaming for Docker containers with stream classification (`stdout`/`stderr`) and safe process lifecycle cleanup.
- **Settings, Audit & Integrations**: SQLite-backed application settings and operation audit trail managed with Flyway migrations, plus a Spring-discovered `IntegrationProvider` registry exposing active providers and Phase 4/5 roadmap slots (Jenkins, ArgoCD).

## Architecture

`dcc-backend` is a **Modular Monolith** built around the **Provider / Adapter** pattern:

```text
src/main/java/com/dcc/
├── DccApplication.java          # Spring Boot entrypoint
├── common/                      # ApiResponse, ApiError, DccException hierarchy, GlobalExceptionHandler, CORS, SQLite dir init
├── system/                      # SystemMetricsProvider -> OshiSystemMetricsProvider, MetricsRingBuffer, SSE broadcaster
├── docker/                      # DockerProvider -> LocalDockerCliProvider, strict command allow-list & input validation
├── logs/                        # ContainerLogService, snapshot & live SSE log streaming
├── environment/                 # Remote SSH Linux/Ubuntu environments, SSH Jump Host tunneling, AES-256-GCM secrets, remote metrics & Docker routing
├── vm/                          # Systemd service inspection/restart, journalctl & custom log file SSE streaming over SSH
├── cicd/                        # Jenkins REST client, live build console, and combined Deploy + VM Service + HTTP Health monitors
├── argocd/                      # ArgoCD REST client (Phase 5 GitOps), application listing & sync with encrypted tokens
├── settings/                    # AppSettingsEntity (SQLite), SettingsService, SettingsUpdatedEvent
├── audit/                       # AuditLogEntity (SQLite), AuditService, paginated query API
└── integration/                 # IntegrationProvider SPI, LocalSystemIntegrationProvider, IntegrationRegistryService
```

### Design Principles

- **Zero External Brokers/Databases**: Embedded SQLite (`./data/dcc.db`) in WAL mode with Flyway migrations (`V1__init.sql`). No Redis, Kafka, Postgres, Prometheus, or Grafana.
- **In-Memory Telemetry**: Metrics snapshots stay in a bounded `MetricsRingBuffer` (default 60 samples, max 300) and are never written to disk.
- **Graceful Degradation**: The backend boots and serves system monitoring, settings, audit, and integrations even when Docker Desktop is offline.

## Prerequisites

- **Java 17** (Eclipse Temurin / OpenJDK 17+)
- **Maven 3.9+**
- **Docker Desktop / Docker Engine** *(optional — required only for live Docker container/image/log operations)*

## Running Locally on Windows

### Option 1: Maven Spring Boot Plugin (Development)

```powershell
cd dcc-backend
mvn spring-boot:run
```

### Option 2: PowerShell Helper Script

```powershell
cd dcc-backend
.\scripts\run-windows.ps1
```

Optional parameters:

```powershell
.\scripts\run-windows.ps1 -Port 8080 -DbPath ".\data\dcc.db" -CorsAllowedOrigins "http://localhost:5173,http://127.0.0.1:5173" -Rebuild
```

### Configuration Environment Variables

| Variable | Default | Description |
| --- | --- | --- |
| `DCC_PORT` | `8080` | HTTP server port (bound to `127.0.0.1`) |
| `DCC_DB_PATH` | `./data/dcc.db` | SQLite database file path (parent directory is auto-created) |
| `DCC_CORS_ALLOWED_ORIGINS` | `http://localhost:5173,http://127.0.0.1:5173` | Comma-separated allowed CORS origins for `/api/**` |

## API Endpoints

All REST endpoints return a standard `ApiResponse<T>` envelope:

```json
{
  "success": true,
  "data": {},
  "error": null,
  "timestamp": "2026-01-01T00:00:00Z"
}
```

### System Monitoring

| Method | Path | Description |
| --- | --- | --- |
| `GET` | `/api/v1/system/health` | Backend health, version, and uptime |
| `GET` | `/api/v1/system/overview` | Host metadata and latest metrics snapshot |
| `GET` | `/api/v1/system/history?limit=60` | Recent metrics snapshots from in-memory ring buffer (max 300) |
| `GET` | `/api/v1/system/metrics/stream` | SSE stream (`text/event-stream`), event `metrics` with `SystemMetricsSnapshot` JSON |

### Docker Management

| Method | Path | Description |
| --- | --- | --- |
| `GET` | `/api/v1/docker/status` | Docker Engine availability and summary (always HTTP 200; `available: false` when offline) |
| `GET` | `/api/v1/docker/containers?all=true` | List containers |
| `GET` | `/api/v1/docker/containers/{id}` | Inspect container details (`envKeys` only — values are never exposed) |
| `POST` | `/api/v1/docker/containers/{id}/start` | Start container (audited) |
| `POST` | `/api/v1/docker/containers/{id}/stop` | Stop container (audited) |
| `POST` | `/api/v1/docker/containers/{id}/restart` | Restart container (audited) |
| `GET` | `/api/v1/docker/containers/stats` | Resource stats for running containers |
| `GET` | `/api/v1/docker/containers/{id}/stats` | Resource stats for a single container |
| `GET` | `/api/v1/docker/images` | List local Docker images |
| `POST` | `/api/v1/docker/images/pull` | Pull image by validated reference (`{ "reference": "nginx:alpine" }`, audited) |
| `DELETE` | `/api/v1/docker/images/{id}?force=false` | Remove Docker image (audited) |

### Centralized Log Viewer

| Method | Path | Description |
| --- | --- | --- |
| `GET` | `/api/v1/logs/containers/{id}?tail=200&timestamps=true` | Fetch bounded container log tail |
| `GET` | `/api/v1/logs/containers/{id}/stream?tail=100&timestamps=true` | SSE stream (`log` and `status` events) |

### Settings, Audit & Integrations

| Method | Path | Description |
| --- | --- | --- |
| `GET` | `/api/v1/settings` | Read persisted application settings |
| `PUT` | `/api/v1/settings` | Validate, persist settings, update sampler interval/buffer, and record `SETTINGS_UPDATE` audit |
| `GET` | `/api/v1/audit` | Paginated, filterable audit log history |
| `GET` | `/api/v1/integrations` | Integration provider statuses and roadmap |

### Remote SSH Environments (Multi-Environment)

All `/api/v1/system/*`, `/api/v1/docker/*`, and `/api/v1/logs/*` endpoints accept `?envId=local|<server-id>` (default `local`).

| Method | Path | Description |
| --- | --- | --- |
| `GET` | `/api/v1/environments` | List built-in `local` environment and saved remote SSH servers (secrets are never returned) |
| `POST` | `/api/v1/environments/test` | Test SSH connectivity (`PASSWORD`, `KEY_PATH`, or `PRIVATE_KEY`), probe OS/Docker, and return SHA-256 host fingerprint |
| `POST` | `/api/v1/environments` | Create and encrypt a remote SSH server in SQLite (`ENVIRONMENT_CREATE` audit) |
| `PUT` | `/api/v1/environments/{id}` | Update a remote SSH server (preserves existing encrypted secret if omitted) |
| `DELETE` | `/api/v1/environments/{id}` | Delete a remote SSH server and stop any active SSE metrics polling for it |
| `GET` | `/api/v1/audit?page=0&size=25&action=&status=` | Paginated audit log query |
| `GET` | `/api/v1/integrations` | Active integration providers + planned roadmap integrations |

## Security Model

- **Localhost-Only Binding**: `server.address: 127.0.0.1` by default — not exposed to the LAN.
- **Strict CORS**: Explicitly allow-listed frontend origins via `dcc.cors.allowed-origins`.
- **No Shell Execution**: Docker CLI commands use `ProcessBuilder` with explicit argument lists and an allow-list of subcommands (`info`, `ps`, `inspect`, `start`, `stop`, `restart`, `stats`, `images`, `pull`, `rmi`, `logs`). `cmd /c`, `powershell`, and `sh -c` are never used.
- **Input Validation & Path Sanitization**: Container IDs, image IDs, image references, and `dockerCliPath` are strictly validated; semicolons in API paths are rejected with HTTP 400.
- **Secret Redaction**: Container inspection returns only environment variable names (`envKeys`), stripping values so secrets are not exposed to the UI.
- **Resource Bounds**: Process execution timeouts, output byte caps, bounded ring buffer, and clean SSE/process teardown prevent runaway memory or zombie processes.

## Running Tests

```powershell
cd dcc-backend
mvn test
```

## Packaging for Windows

Build the executable fat JAR into `dist/`:

```powershell
cd dcc-backend
.\scripts\package-windows.ps1
```

Build both the fat JAR and an optional native Windows app-image (requires `jpackage` from JDK 17+):

```powershell
.\scripts\package-windows.ps1 -BuildAppImage
```

## Roadmap

- **Phase 1 (Implemented)**: Local System Monitoring (OSHI + in-memory ring buffer + SSE)
- **Phase 2 (Implemented)**: Local Docker Engine Management (containers, stats, images)
- **Phase 3 (Implemented)**: Centralized Container Log Viewer (tail + live SSE stream)
- **Phase 4 (Planned)**: Jenkins CI/CD Integration (`IntegrationProvider`)
- **Phase 5 (Planned)**: ArgoCD GitOps Integration (`IntegrationProvider`)
