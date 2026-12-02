# DevOps Control Center - Backend

REST và Server-Sent Events (SSE) backend của DevOps Control Center (DCC).
Ứng dụng được tối ưu cho Windows desktop, chạy local-first tại `127.0.0.1`,
lưu dữ liệu trong SQLite và không yêu cầu Redis, message broker hay dịch vụ cơ sở dữ liệu ngoài.

Phiên bản: `0.1.0`

## Tính năng

- Giám sát tài nguyên máy local: CPU, RAM, disk, network và thông tin hệ điều hành.
- Luồng telemetry realtime qua SSE, kèm lịch sử in-memory có giới hạn.
- Quản lý container, image, volume và Docker Hub từ Docker Engine local.
- Theo dõi log container bằng snapshot hoặc luồng SSE.
- Quản lý máy Linux/Ubuntu từ xa qua SSH, gồm Docker và SSH jump host.
- Quản lý systemd service và journalctl trên môi trường SSH.
- Kết nối Jenkins để xem job/build, trigger build, xem console và giám sát deployment.
- Kết nối ArgoCD để xem application và trigger sync.
- Kết nối Vercel, Render, Neon và Supabase để tổng hợp resource FE/BE/DB, health và deploy.
- SQLite, Flyway migration, audit log, cài đặt ứng dụng và SPI integration provider.
- Hỗ trợ đóng gói frontend React vào cùng JAR để chạy như một ứng dụng Windows đơn giản.

## Công nghệ

| Thành phần | Công nghệ |
| --- | --- |
| Runtime | Java 17 |
| Web framework | Spring Boot 3.4 |
| Persistence | SQLite, Spring Data JPA, Hibernate Community Dialect |
| Migration | Flyway |
| System metrics | OSHI |
| Remote access | SSHJ, BouncyCastle |
| Secret encryption | AES-256-GCM |
| Build | Maven |
| API streaming | Server-Sent Events (SSE) |

## Cấu trúc dự án

```text
src/main/java/com/dcc/
├── argocd/         # ArgoCD REST client và integration provider
├── audit/          # Audit entity và truy vấn lịch sử
├── cicd/           # Jenkins client, build console và deployment monitor
├── common/         # API response/error, cấu hình, exception và SPA forwarding
├── docker/         # Docker CLI provider, validation và Docker integration
├── environment/    # Local/SSH environment, metrics, Docker và secret encryption
├── integration/    # IntegrationProvider SPI và registry
├── logs/           # Container log snapshot và SSE
├── settings/       # Cài đặt ứng dụng
├── system/         # OSHI metrics và telemetry stream
└── vm/             # systemd service và journalctl/log files qua SSH
```

## Yêu cầu

- JDK 17 trở lên
- Maven 3.9 trở lên
- Docker Desktop hoặc Docker Engine khi sử dụng Docker/Container/Log
- Windows PowerShell hoặc Windows Terminal

Không bắt buộc cài Docker để backend khởi động. Các endpoint Docker sẽ trả trạng thái
không khả dụng rõ ràng thay vì làm sập toàn bộ ứng dụng.

## Chạy ứng dụng

Chạy bằng Maven:

```powershell
cd dcc-backend
mvn spring-boot:run
```

Hoặc dùng script Windows:

```powershell
cd dcc-backend
.\scripts\run-windows.ps1
```

Script hỗ trợ các tùy chọn:

```powershell
.\scripts\run-windows.ps1 `
  -Port 8080 `
  -DbPath ".\data\dcc.db" `
  -CorsAllowedOrigins "http://localhost:5173,http://127.0.0.1:5173" `
  -Rebuild
```

Sau khi khởi động:

- API: `http://127.0.0.1:8080`
- Health: `http://127.0.0.1:8080/api/v1/system/health`

## Cấu hình

| Biến môi trường | Mặc định | Mô tả |
| --- | --- | --- |
| `DCC_PORT` | `8080` | Cổng HTTP |
| `DCC_DB_PATH` | `./data/dcc.db` | Đường dẫn file SQLite |
| `DCC_CORS_ALLOWED_ORIGINS` | `http://localhost:5173,http://127.0.0.1:5173` | Danh sách origin CORS, phân tách bằng dấu phẩy |
| `DCC_AUDIT_ENABLED` | `false` | Bật hoặc tắt ghi audit |
| `DCC_SECURITY_MASTER_KEY` | trống | Master key Base64 32 byte dùng mã hóa secret |
| `DCC_SECURITY_MASTER_KEY_FILE` | `./data/.dcc-master.key` | File master key tự động tạo nếu không cấu hình key |

Nếu `DCC_SECURITY_MASTER_KEY` không được đặt, backend tự tạo và lưu master key tại
`./data/.dcc-master.key`. Sao lưu an toàn file này cùng SQLite database: mất hoặc thay key
sẽ khiến các SSH token/credential đã mã hóa không thể giải mã.

## REST API

Backend dùng envelope `ApiResponse<T>` cho response JSON thông thường:

```json
{
  "success": true,
  "data": {},
  "error": null,
  "timestamp": "2026-01-01T00:00:00Z"
}
```

### System

| Method | Endpoint | Mô tả |
| --- | --- | --- |
| `GET` | `/api/v1/system/health` | Trạng thái backend |
| `GET` | `/api/v1/system/overview` | Snapshot hệ thống và Docker |
| `GET` | `/api/v1/system/history?limit=60` | Lịch sử metrics trong bộ nhớ |
| `GET` | `/api/v1/system/metrics/stream` | SSE metrics realtime |

### Environment và SSH

| Method | Endpoint | Mô tả |
| --- | --- | --- |
| `GET` | `/api/v1/environments` | Liệt kê môi trường local và SSH |
| `POST` | `/api/v1/environments/test` | Kiểm tra kết nối SSH |
| `POST` | `/api/v1/environments` | Tạo môi trường SSH |
| `PUT` | `/api/v1/environments/{id}` | Cập nhật môi trường SSH |
| `DELETE` | `/api/v1/environments/{id}` | Xóa môi trường SSH |
| `GET` | `/api/v1/environments/{id}/summary` | Tổng quan môi trường |
| `GET` | `/api/v1/environments/{id}/discover-vms` | Khám phá VM đã biết |

Các endpoint system, Docker và log hỗ trợ tham số `envId=local` hoặc `envId=<server-id>`
để định tuyến thao tác sang máy local hoặc máy SSH đã lưu.

### Docker

| Method | Endpoint | Mô tả |
| --- | --- | --- |
| `GET` | `/api/v1/docker/status` | Trạng thái Docker Engine |
| `GET` | `/api/v1/docker/containers` | Danh sách container |
| `GET` | `/api/v1/docker/containers/{id}` | Chi tiết container; environment chỉ trả tên key |
| `POST` | `/api/v1/docker/containers/{id}/start` | Start container |
| `POST` | `/api/v1/docker/containers/{id}/stop` | Stop container |
| `POST` | `/api/v1/docker/containers/{id}/restart` | Restart container |
| `GET` | `/api/v1/docker/containers/stats` | Stats tất cả container |
| `GET` | `/api/v1/docker/containers/{id}/stats` | Stats một container |
| `GET` | `/api/v1/docker/images` | Danh sách image |
| `POST` | `/api/v1/docker/images/pull` | Pull Docker image |
| `DELETE` | `/api/v1/docker/images/{id}` | Xóa image |
| `GET` | `/api/v1/docker/volumes` | Danh sách volume |
| `DELETE` | `/api/v1/docker/volumes/{name}` | Xóa volume |
| `GET` | `/api/v1/docker/hub/search` | Tìm image trên Docker Hub |

### Log và VM

| Method | Endpoint | Mô tả |
| --- | --- | --- |
| `GET` | `/api/v1/logs/containers/{id}` | Lấy snapshot log container |
| `GET` | `/api/v1/logs/containers/{id}/stream` | SSE log container |
| `GET` | `/api/v1/vm/services` | Liệt kê systemd service |
| `GET` | `/api/v1/vm/services/{unit}` | Chi tiết systemd service |
| `POST` | `/api/v1/vm/services/{unit}/restart` | Restart systemd service |
| `GET` | `/api/v1/vm/logs/stream` | SSE journalctl/log stream |
| `GET` | `/api/v1/vm/files/logs/stream` | SSE log file tùy chỉnh |

### Jenkins, ArgoCD, Settings và Audit

| Method | Endpoint | Mô tả |
| --- | --- | --- |
| `GET/PUT` | `/api/v1/settings` | Đọc hoặc cập nhật cài đặt |
| `GET` | `/api/v1/audit` | Truy vấn audit theo trang và bộ lọc |
| `GET` | `/api/v1/integrations` | Trạng thái integration provider |
| `GET/POST/PUT/DELETE` | `/api/v1/cicd/jenkins/**` | Quản lý Jenkins và build |
| `GET/POST/DELETE` | `/api/v1/cicd/monitors/**` | Quản lý deployment monitor |
| `GET/POST/DELETE` | `/api/v1/argocd/connections/**` | Quản lý kết nối và sync ArgoCD |

### Cloud Apps

| Method | Endpoint | Mô tả |
| --- | --- | --- |
| `GET/POST` | `/api/v1/cloud/connections` | Liệt kê hoặc tạo kết nối Vercel, Render, Neon, Supabase |
| `PUT/DELETE` | `/api/v1/cloud/connections/{id}` | Cập nhật hoặc xóa kết nối |
| `POST` | `/api/v1/cloud/connections/test` | Kiểm tra credentials trước khi lưu |
| `POST` | `/api/v1/cloud/connections/{id}/test` | Kiểm tra kết nối đã lưu |
| `GET` | `/api/v1/cloud/resources?layer=FE|BE|DB` | Tổng hợp cloud resources theo nhóm |
| `POST` | `/api/v1/cloud/connections/{id}/resources/{resourceId}/redeploy` | Trigger redeploy cho Vercel/Render |
| `POST` | `/api/v1/cloud/connections/{id}/health-check` | Gọi health-check URL đã cấu hình |

Token được mã hóa AES-256-GCM trong SQLite; API chỉ trả `hasToken`. API base URL có thể
được tùy chỉnh nhưng phải dùng HTTPS; request không theo redirect và từ chối hostname
resolve về địa chỉ private/local. Health-check cũng áp dụng các giới hạn này.

## Bảo mật

- Backend chỉ bind `127.0.0.1` theo cấu hình mặc định.
- CORS chỉ cho phép origin được cấu hình.
- Docker chạy bằng `ProcessBuilder` với allow-list subcommand; không dùng `shell -c`.
- Container inspection không trả giá trị biến môi trường, chỉ trả tên key.
- SSH credential và integration token được mã hóa AES-256-GCM trước khi lưu SQLite.
- SSH host key fingerprint được pin theo mô hình trust-on-first-use.
- Process timeout, giới hạn output và cleanup luồng giúp tránh process treo hoặc rò rỉ tài nguyên.

## Kiểm thử

```powershell
cd dcc-backend
mvn test
```

## Đóng gói Windows

Tạo fat JAR và launcher trong `dist/`:

```powershell
cd dcc-backend
.\scripts\package-windows.ps1
```

Chạy test, build frontend rồi đóng gói thành một JAR:

```powershell
.\scripts\package-windows.ps1 -BundleFrontend
```

Tạo thêm Windows app-image bằng `jpackage`:

```powershell
.\scripts\package-windows.ps1 -BundleFrontend -BuildAppImage
```

Kết quả nằm trong `dcc-backend/dist/`. `-BuildAppImage` yêu cầu JDK có sẵn `jpackage`.
