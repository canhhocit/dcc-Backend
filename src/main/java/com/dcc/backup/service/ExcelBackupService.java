package com.dcc.backup.service;

import com.dcc.argocd.entity.ArgoCdConnectionEntity;
import com.dcc.argocd.repository.ArgoCdConnectionRepository;
import com.dcc.audit.service.AuditService;
import com.dcc.auth.security.AuthContext;
import com.dcc.backup.dto.ExcelImportResultDto;
import com.dcc.backup.dto.ExcelImportResultDto.ScopeSummary;
import com.dcc.cicd.entity.DeployMonitorEntity;
import com.dcc.cicd.entity.JenkinsConnectionEntity;
import com.dcc.cicd.repository.DeployMonitorRepository;
import com.dcc.cicd.repository.JenkinsConnectionRepository;
import com.dcc.cloud.entity.CloudConnectionEntity;
import com.dcc.cloud.repository.CloudConnectionRepository;
import com.dcc.common.exception.ValidationException;
import com.dcc.environment.entity.RemoteEnvironmentEntity;
import com.dcc.environment.repository.RemoteEnvironmentRepository;
import com.dcc.environment.security.SecretCryptoService;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class ExcelBackupService {

    public static final Set<String> ALL_SCOPES = Set.of("SERVERS", "CICD", "ARGOCD", "CLOUD");

    private final RemoteEnvironmentRepository environmentRepo;
    private final JenkinsConnectionRepository jenkinsRepo;
    private final DeployMonitorRepository monitorRepo;
    private final ArgoCdConnectionRepository argoRepo;
    private final CloudConnectionRepository cloudRepo;
    private final SecretCryptoService cryptoService;
    private final AuditService auditService;

    public ExcelBackupService(
            RemoteEnvironmentRepository environmentRepo,
            JenkinsConnectionRepository jenkinsRepo,
            DeployMonitorRepository monitorRepo,
            ArgoCdConnectionRepository argoRepo,
            CloudConnectionRepository cloudRepo,
            SecretCryptoService cryptoService,
            AuditService auditService
    ) {
        this.environmentRepo = environmentRepo;
        this.jenkinsRepo = jenkinsRepo;
        this.monitorRepo = monitorRepo;
        this.argoRepo = argoRepo;
        this.cloudRepo = cloudRepo;
        this.cryptoService = cryptoService;
        this.auditService = auditService;
    }

    @Transactional(readOnly = true)
    public byte[] exportExcel(Set<String> requestedScopes, boolean includeSecrets) {
        Set<String> scopes = normalizeScopes(requestedScopes);
        try (XSSFWorkbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            CellStyle headerStyle = createHeaderStyle(workbook);

            if (scopes.contains("SERVERS")) {
                writeServersSheet(workbook, headerStyle, includeSecrets);
            }
            if (scopes.contains("CICD")) {
                writeJenkinsSheet(workbook, headerStyle, includeSecrets);
                writeDeployMonitorsSheet(workbook, headerStyle);
            }
            if (scopes.contains("ARGOCD")) {
                writeArgoCdSheet(workbook, headerStyle, includeSecrets);
            }
            if (scopes.contains("CLOUD")) {
                writeCloudAppsSheet(workbook, headerStyle, includeSecrets);
            }

            workbook.write(out);
            auditService.record("BACKUP_EXPORT_EXCEL", "BACKUP", "EXCEL", "SUCCESS",
                    "Exported Excel backup scopes=" + scopes + ", includeSecrets=" + includeSecrets);
            return out.toByteArray();
        } catch (IOException ex) {
            throw new ValidationException("Failed to generate Excel backup: " + ex.getMessage());
        }
    }

    @Transactional
    public ExcelImportResultDto importExcel(InputStream inputStream, boolean overwrite) {
        if (inputStream == null) {
            throw new ValidationException("Excel file is required");
        }
        try (Workbook workbook = new XSSFWorkbook(inputStream)) {
            Map<String, ScopeSummary> details = new LinkedHashMap<>();
            List<String> warnings = new ArrayList<>();

            Sheet serversSheet = workbook.getSheet("Servers");
            if (serversSheet != null) {
                details.put("SERVERS", importServers(serversSheet, overwrite, warnings));
            }
            Sheet jenkinsSheet = workbook.getSheet("Jenkins");
            if (jenkinsSheet != null) {
                details.put("JENKINS", importJenkins(jenkinsSheet, overwrite, warnings));
            }
            Sheet monitorsSheet = workbook.getSheet("DeployMonitors");
            if (monitorsSheet != null) {
                details.put("DEPLOY_MONITORS", importDeployMonitors(monitorsSheet, overwrite, warnings));
            }
            Sheet argoSheet = workbook.getSheet("ArgoCD");
            if (argoSheet != null) {
                details.put("ARGOCD", importArgoCd(argoSheet, overwrite, warnings));
            }
            Sheet cloudSheet = workbook.getSheet("CloudApps");
            if (cloudSheet != null) {
                details.put("CLOUD", importCloudApps(cloudSheet, overwrite, warnings));
            }

            if (details.isEmpty()) {
                throw new ValidationException(
                        "No recognized sheets found. Expected one or more of: Servers, Jenkins, DeployMonitors, ArgoCD, CloudApps");
            }

            int totalImported = details.values().stream().mapToInt(ScopeSummary::imported).sum();
            int totalUpdated = details.values().stream().mapToInt(ScopeSummary::updated).sum();
            int totalSkipped = details.values().stream().mapToInt(ScopeSummary::skipped).sum();

            auditService.record("BACKUP_IMPORT_EXCEL", "BACKUP", "EXCEL", "SUCCESS",
                    "Imported=" + totalImported + ", Updated=" + totalUpdated + ", Skipped=" + totalSkipped);
            return new ExcelImportResultDto(totalImported, totalUpdated, totalSkipped, details, warnings);
        } catch (ValidationException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ValidationException("Invalid or unreadable .xlsx file: " + ex.getMessage());
        }
    }

    private void writeServersSheet(XSSFWorkbook wb, CellStyle headerStyle, boolean includeSecrets) {
        String userId = AuthContext.currentUserId();
        List<RemoteEnvironmentEntity> all = new ArrayList<>(userId != null
                ? environmentRepo.findAllByUserIdOrderByNameAsc(userId)
                : environmentRepo.findAll());
        Map<String, String> idToName = new HashMap<>();
        for (RemoteEnvironmentEntity e : all) {
            idToName.put(e.getId(), e.getName());
        }
        // Jump hosts first
        all.sort((a, b) -> Boolean.compare(a.getJumpEnvId() != null, b.getJumpEnvId() != null));

        Sheet sheet = wb.createSheet("Servers");
        List<String> headers = List.of(
                "name", "type", "host", "port", "username", "auth_type", "key_path",
                "secret", "passphrase", "docker_enabled", "jump_server_name",
                "pinned_services", "health_check_url"
        );
        writeHeader(sheet, headerStyle, headers);
        int rowIdx = 1;
        for (RemoteEnvironmentEntity e : all) {
            String secret = includeSecrets ? decryptSafe(e.getEncryptedSecret()) : "";
            String passphrase = includeSecrets ? decryptSafe(e.getEncryptedPassphrase()) : "";
            String jumpName = e.getJumpEnvId() == null ? "" : idToName.getOrDefault(e.getJumpEnvId(), "");
            writeRow(sheet, rowIdx++, List.of(
                    nonNull(e.getName()),
                    nonNull(e.getType()),
                    nonNull(e.getHost()),
                    String.valueOf(e.getPort()),
                    nonNull(e.getUsername()),
                    nonNull(e.getAuthType()),
                    nonNull(e.getKeyPath()),
                    secret,
                    passphrase,
                    String.valueOf(e.isDockerEnabled()),
                    jumpName,
                    nonNull(e.getPinnedServices()),
                    nonNull(e.getHealthCheckUrl())
            ));
        }
        autoSize(sheet, headers.size());
    }

    private void writeJenkinsSheet(XSSFWorkbook wb, CellStyle headerStyle, boolean includeSecrets) {
        String userId = AuthContext.currentUserId();
        List<JenkinsConnectionEntity> list = userId != null
                ? jenkinsRepo.findAllByUserIdOrderByNameAsc(userId)
                : jenkinsRepo.findAll();
        Sheet sheet = wb.createSheet("Jenkins");
        List<String> headers = List.of("name", "base_url", "username", "api_token", "insecure_tls");
        writeHeader(sheet, headerStyle, headers);
        int rowIdx = 1;
        for (JenkinsConnectionEntity j : list) {
            writeRow(sheet, rowIdx++, List.of(
                    nonNull(j.getName()),
                    nonNull(j.getBaseUrl()),
                    nonNull(j.getUsername()),
                    includeSecrets ? decryptSafe(j.getEncryptedToken()) : "",
                    String.valueOf(j.isInsecureTls())
            ));
        }
        autoSize(sheet, headers.size());
    }

    private void writeDeployMonitorsSheet(XSSFWorkbook wb, CellStyle headerStyle) {
        String userId = AuthContext.currentUserId();
        Map<String, String> jenkinsIdToName = new HashMap<>();
        (userId != null ? jenkinsRepo.findAllByUserIdOrderByNameAsc(userId) : jenkinsRepo.findAll())
                .forEach(j -> jenkinsIdToName.put(j.getId(), j.getName()));
        Map<String, String> envIdToName = new HashMap<>();
        (userId != null ? environmentRepo.findAllByUserIdOrderByNameAsc(userId) : environmentRepo.findAll())
                .forEach(e -> envIdToName.put(e.getId(), e.getName()));

        Sheet sheet = wb.createSheet("DeployMonitors");
        List<String> headers = List.of("name", "jenkins_name", "job_name", "server_name", "service_name", "health_url");
        writeHeader(sheet, headerStyle, headers);
        int rowIdx = 1;
        List<DeployMonitorEntity> monitors = userId != null
                ? monitorRepo.findAllByUserIdOrderByNameAsc(userId)
                : monitorRepo.findAll();
        for (DeployMonitorEntity m : monitors) {
            writeRow(sheet, rowIdx++, List.of(
                    nonNull(m.getName()),
                    jenkinsIdToName.getOrDefault(m.getJenkinsConnectionId(), ""),
                    nonNull(m.getJobName()),
                    m.getEnvironmentId() == null ? "" : envIdToName.getOrDefault(m.getEnvironmentId(), ""),
                    nonNull(m.getServiceName()),
                    nonNull(m.getHealthUrl())
            ));
        }
        autoSize(sheet, headers.size());
    }

    private void writeArgoCdSheet(XSSFWorkbook wb, CellStyle headerStyle, boolean includeSecrets) {
        String userId = AuthContext.currentUserId();
        List<ArgoCdConnectionEntity> list = userId != null
                ? argoRepo.findAllByUserIdOrderByNameAsc(userId)
                : argoRepo.findAll();
        Sheet sheet = wb.createSheet("ArgoCD");
        List<String> headers = List.of("name", "base_url", "auth_token", "insecure_tls");
        writeHeader(sheet, headerStyle, headers);
        int rowIdx = 1;
        for (ArgoCdConnectionEntity a : list) {
            writeRow(sheet, rowIdx++, List.of(
                    nonNull(a.getName()),
                    nonNull(a.getBaseUrl()),
                    includeSecrets ? decryptSafe(a.getEncryptedToken()) : "",
                    String.valueOf(a.isInsecureTls())
            ));
        }
        autoSize(sheet, headers.size());
    }

    private void writeCloudAppsSheet(XSSFWorkbook wb, CellStyle headerStyle, boolean includeSecrets) {
        String userId = AuthContext.currentUserId();
        List<CloudConnectionEntity> list = userId != null
                ? cloudRepo.findAllByUserIdOrderByNameAsc(userId)
                : cloudRepo.findAll();
        Sheet sheet = wb.createSheet("CloudApps");
        List<String> headers = List.of("name", "provider", "layer", "base_url", "project_ref", "api_token", "health_check_url");
        writeHeader(sheet, headerStyle, headers);
        int rowIdx = 1;
        for (CloudConnectionEntity c : list) {
            writeRow(sheet, rowIdx++, List.of(
                    nonNull(c.getName()),
                    nonNull(c.getProvider()),
                    nonNull(c.getLayer()),
                    nonNull(c.getBaseUrl()),
                    nonNull(c.getProjectRef()),
                    includeSecrets ? decryptSafe(c.getApiTokenEncrypted()) : "",
                    nonNull(c.getHealthCheckUrl())
            ));
        }
        autoSize(sheet, headers.size());
    }

    private ScopeSummary importServers(Sheet sheet, boolean overwrite, List<String> warnings) {
        String userId = AuthContext.currentUserId();
        Map<String, RemoteEnvironmentEntity> byName = new HashMap<>();
        (userId != null ? environmentRepo.findAllByUserIdOrderByNameAsc(userId) : environmentRepo.findAll())
                .forEach(e -> byName.put(e.getName().toLowerCase(Locale.ROOT), e));

        int imported = 0, updated = 0, skipped = 0;
        List<Map<String, String>> rows = readRows(sheet);
        Map<String, String> pendingJumpNames = new HashMap<>();
        String now = Instant.now().toString();

        for (Map<String, String> row : rows) {
            String name = trimOrNull(row.get("name"));
            String host = trimOrNull(row.get("host"));
            String username = trimOrNull(row.get("username"));
            if (name == null || host == null || username == null) {
                skipped++;
                warnings.add("Servers: skipped row with missing name, host, or username");
                continue;
            }
            RemoteEnvironmentEntity existing = byName.get(name.toLowerCase(Locale.ROOT));
            if (existing != null && !overwrite) {
                skipped++;
                continue;
            }
            RemoteEnvironmentEntity entity = existing != null ? existing : new RemoteEnvironmentEntity();
            if (existing == null) {
                entity.setId(UUID.randomUUID().toString());
                entity.setUserId(userId);
                entity.setCreatedAt(now);
            }
            entity.setName(name);
            entity.setType(defaultIfBlank(row.get("type"), "SSH_LINUX"));
            entity.setHost(host);
            entity.setPort(parsePort(row.get("port"), 22));
            entity.setUsername(username);
            entity.setAuthType(defaultIfBlank(row.get("auth_type"), "PASSWORD").toUpperCase(Locale.ROOT));
            entity.setKeyPath(trimOrNull(row.get("key_path")));

            String secret = trimOrNull(row.get("secret"));
            if (secret != null) {
                entity.setEncryptedSecret(cryptoService.encrypt(secret));
            }
            String passphrase = trimOrNull(row.get("passphrase"));
            if (passphrase != null) {
                entity.setEncryptedPassphrase(cryptoService.encrypt(passphrase));
            }
            entity.setDockerEnabled(Boolean.parseBoolean(defaultIfBlank(row.get("docker_enabled"), "false")));
            entity.setPinnedServices(trimOrNull(row.get("pinned_services")));
            entity.setHealthCheckUrl(trimOrNull(row.get("health_check_url")));
            entity.setUpdatedAt(now);

            RemoteEnvironmentEntity saved = environmentRepo.save(entity);
            byName.put(saved.getName().toLowerCase(Locale.ROOT), saved);

            String jumpName = trimOrNull(row.get("jump_server_name"));
            if (jumpName != null) {
                pendingJumpNames.put(saved.getId(), jumpName);
            } else {
                saved.setJumpEnvId(null);
            }

            if (existing != null) updated++;
            else imported++;
        }

        for (Map.Entry<String, String> entry : pendingJumpNames.entrySet()) {
            RemoteEnvironmentEntity target = environmentRepo.findById(entry.getKey()).orElse(null);
            RemoteEnvironmentEntity jump = byName.get(entry.getValue().toLowerCase(Locale.ROOT));
            if (target != null && jump != null && !target.getId().equals(jump.getId())) {
                target.setJumpEnvId(jump.getId());
                environmentRepo.save(target);
            } else if (target != null && jump == null) {
                warnings.add("Servers: jump host '" + entry.getValue() + "' not found for '" + target.getName() + "'");
            }
        }
        return new ScopeSummary(imported, updated, skipped);
    }

    private ScopeSummary importJenkins(Sheet sheet, boolean overwrite, List<String> warnings) {
        String userId = AuthContext.currentUserId();
        Map<String, JenkinsConnectionEntity> byName = new HashMap<>();
        (userId != null ? jenkinsRepo.findAllByUserIdOrderByNameAsc(userId) : jenkinsRepo.findAll())
                .forEach(j -> byName.put(j.getName().toLowerCase(Locale.ROOT), j));

        int imported = 0, updated = 0, skipped = 0;
        String now = Instant.now().toString();
        for (Map<String, String> row : readRows(sheet)) {
            String name = trimOrNull(row.get("name"));
            String baseUrl = trimOrNull(row.get("base_url"));
            String username = trimOrNull(row.get("username"));
            String token = trimOrNull(row.get("api_token"));
            if (name == null || baseUrl == null || username == null) {
                skipped++;
                warnings.add("Jenkins: skipped row with missing name, base_url, or username");
                continue;
            }
            JenkinsConnectionEntity existing = byName.get(name.toLowerCase(Locale.ROOT));
            if (existing != null && !overwrite) {
                skipped++;
                continue;
            }
            if (existing == null && token == null) {
                skipped++;
                warnings.add("Jenkins: skipped '" + name + "' because api_token is blank");
                continue;
            }
            JenkinsConnectionEntity entity = existing != null ? existing : new JenkinsConnectionEntity();
            if (existing == null) {
                entity.setId(UUID.randomUUID().toString());
                entity.setUserId(userId);
                entity.setCreatedAt(now);
            }
            entity.setName(name);
            entity.setBaseUrl(baseUrl);
            entity.setUsername(username);
            if (token != null) {
                entity.setEncryptedToken(cryptoService.encrypt(token));
            }
            entity.setInsecureTls(Boolean.parseBoolean(defaultIfBlank(row.get("insecure_tls"), "false")));
            entity.setUpdatedAt(now);
            jenkinsRepo.save(entity);
            if (existing != null) updated++;
            else imported++;
        }
        return new ScopeSummary(imported, updated, skipped);
    }

    private ScopeSummary importDeployMonitors(Sheet sheet, boolean overwrite, List<String> warnings) {
        String userId = AuthContext.currentUserId();
        Map<String, DeployMonitorEntity> byName = new HashMap<>();
        (userId != null ? monitorRepo.findAllByUserIdOrderByNameAsc(userId) : monitorRepo.findAll())
                .forEach(m -> byName.put(m.getName().toLowerCase(Locale.ROOT), m));
        Map<String, JenkinsConnectionEntity> jenkinsByName = new HashMap<>();
        (userId != null ? jenkinsRepo.findAllByUserIdOrderByNameAsc(userId) : jenkinsRepo.findAll())
                .forEach(j -> jenkinsByName.put(j.getName().toLowerCase(Locale.ROOT), j));
        Map<String, RemoteEnvironmentEntity> envByName = new HashMap<>();
        (userId != null ? environmentRepo.findAllByUserIdOrderByNameAsc(userId) : environmentRepo.findAll())
                .forEach(e -> envByName.put(e.getName().toLowerCase(Locale.ROOT), e));

        int imported = 0, updated = 0, skipped = 0;
        String now = Instant.now().toString();
        for (Map<String, String> row : readRows(sheet)) {
            String name = trimOrNull(row.get("name"));
            String jenkinsName = trimOrNull(row.get("jenkins_name"));
            String jobName = trimOrNull(row.get("job_name"));
            if (name == null || jenkinsName == null || jobName == null) {
                skipped++;
                warnings.add("DeployMonitors: skipped row with missing name, jenkins_name, or job_name");
                continue;
            }
            JenkinsConnectionEntity jenkins = jenkinsByName.get(jenkinsName.toLowerCase(Locale.ROOT));
            if (jenkins == null) {
                skipped++;
                warnings.add("DeployMonitors: skipped '" + name + "' because Jenkins '" + jenkinsName + "' was not found");
                continue;
            }
            DeployMonitorEntity existing = byName.get(name.toLowerCase(Locale.ROOT));
            if (existing != null && !overwrite) {
                skipped++;
                continue;
            }
            DeployMonitorEntity entity = existing != null ? existing : new DeployMonitorEntity();
            if (existing == null) {
                entity.setId(UUID.randomUUID().toString());
                entity.setUserId(userId);
                entity.setCreatedAt(now);
            }
            entity.setName(name);
            entity.setJenkinsConnectionId(jenkins.getId());
            entity.setJobName(jobName);

            String serverName = trimOrNull(row.get("server_name"));
            if (serverName != null) {
                RemoteEnvironmentEntity env = envByName.get(serverName.toLowerCase(Locale.ROOT));
                if (env != null) entity.setEnvironmentId(env.getId());
                else warnings.add("DeployMonitors: server '" + serverName + "' not found for '" + name + "'");
            } else {
                entity.setEnvironmentId(null);
            }
            entity.setServiceName(trimOrNull(row.get("service_name")));
            entity.setHealthUrl(trimOrNull(row.get("health_url")));
            entity.setUpdatedAt(now);
            monitorRepo.save(entity);
            if (existing != null) updated++;
            else imported++;
        }
        return new ScopeSummary(imported, updated, skipped);
    }

    private ScopeSummary importArgoCd(Sheet sheet, boolean overwrite, List<String> warnings) {
        String userId = AuthContext.currentUserId();
        Map<String, ArgoCdConnectionEntity> byName = new HashMap<>();
        (userId != null ? argoRepo.findAllByUserIdOrderByNameAsc(userId) : argoRepo.findAll())
                .forEach(a -> byName.put(a.getName().toLowerCase(Locale.ROOT), a));

        int imported = 0, updated = 0, skipped = 0;
        String now = Instant.now().toString();
        for (Map<String, String> row : readRows(sheet)) {
            String name = trimOrNull(row.get("name"));
            String baseUrl = trimOrNull(row.get("base_url"));
            String token = trimOrNull(row.get("auth_token"));
            if (name == null || baseUrl == null) {
                skipped++;
                warnings.add("ArgoCD: skipped row with missing name or base_url");
                continue;
            }
            ArgoCdConnectionEntity existing = byName.get(name.toLowerCase(Locale.ROOT));
            if (existing != null && !overwrite) {
                skipped++;
                continue;
            }
            if (existing == null && token == null) {
                skipped++;
                warnings.add("ArgoCD: skipped '" + name + "' because auth_token is blank");
                continue;
            }
            ArgoCdConnectionEntity entity = existing != null ? existing : new ArgoCdConnectionEntity();
            if (existing == null) {
                entity.setId(UUID.randomUUID().toString());
                entity.setUserId(userId);
                entity.setCreatedAt(now);
            }
            entity.setName(name);
            entity.setBaseUrl(baseUrl);
            if (token != null) {
                entity.setEncryptedToken(cryptoService.encrypt(token));
            }
            entity.setInsecureTls(Boolean.parseBoolean(defaultIfBlank(row.get("insecure_tls"), "false")));
            entity.setUpdatedAt(now);
            argoRepo.save(entity);
            if (existing != null) updated++;
            else imported++;
        }
        return new ScopeSummary(imported, updated, skipped);
    }

    private ScopeSummary importCloudApps(Sheet sheet, boolean overwrite, List<String> warnings) {
        String userId = AuthContext.currentUserId();
        Map<String, CloudConnectionEntity> byName = new HashMap<>();
        (userId != null ? cloudRepo.findAllByUserIdOrderByNameAsc(userId) : cloudRepo.findAll())
                .forEach(c -> byName.put(c.getName().toLowerCase(Locale.ROOT), c));

        int imported = 0, updated = 0, skipped = 0;
        String now = Instant.now().toString();
        for (Map<String, String> row : readRows(sheet)) {
            String name = trimOrNull(row.get("name"));
            String provider = trimOrNull(row.get("provider"));
            String baseUrl = trimOrNull(row.get("base_url"));
            String token = trimOrNull(row.get("api_token"));
            if (name == null || provider == null || baseUrl == null) {
                skipped++;
                warnings.add("CloudApps: skipped row with missing name, provider, or base_url");
                continue;
            }
            CloudConnectionEntity existing = byName.get(name.toLowerCase(Locale.ROOT));
            if (existing != null && !overwrite) {
                skipped++;
                continue;
            }
            if (existing == null && token == null) {
                skipped++;
                warnings.add("CloudApps: skipped '" + name + "' because api_token is blank");
                continue;
            }
            CloudConnectionEntity entity = existing != null ? existing : new CloudConnectionEntity();
            if (existing == null) {
                entity.setId(UUID.randomUUID().toString());
                entity.setUserId(userId);
                entity.setCreatedAt(now);
            }
            entity.setName(name);
            entity.setProvider(provider.toUpperCase(Locale.ROOT));
            entity.setLayer(defaultIfBlank(row.get("layer"), "BE").toUpperCase(Locale.ROOT));
            entity.setBaseUrl(baseUrl);
            entity.setProjectRef(trimOrNull(row.get("project_ref")));
            if (token != null) {
                entity.setApiTokenEncrypted(cryptoService.encrypt(token));
            }
            entity.setHealthCheckUrl(trimOrNull(row.get("health_check_url")));
            entity.setUpdatedAt(now);
            cloudRepo.save(entity);
            if (existing != null) updated++;
            else imported++;
        }
        return new ScopeSummary(imported, updated, skipped);
    }

    private String decryptSafe(String encrypted) {
        if (encrypted == null || encrypted.isBlank()) return "";
        try {
            return cryptoService.decrypt(encrypted);
        } catch (RuntimeException ex) {
            return "";
        }
    }

    private static Set<String> normalizeScopes(Set<String> raw) {
        if (raw == null || raw.isEmpty()) return ALL_SCOPES;
        Set<String> normalized = new java.util.LinkedHashSet<>();
        for (String item : raw) {
            if (item == null || item.isBlank()) continue;
            String upper = item.trim().toUpperCase(Locale.ROOT);
            if (!ALL_SCOPES.contains(upper)) {
                throw new ValidationException("Unsupported export scope: " + item);
            }
            normalized.add(upper);
        }
        return normalized.isEmpty() ? ALL_SCOPES : normalized;
    }

    private static CellStyle createHeaderStyle(Workbook workbook) {
        CellStyle style = workbook.createCellStyle();
        Font font = workbook.createFont();
        font.setBold(true);
        style.setFont(font);
        return style;
    }

    private static void writeHeader(Sheet sheet, CellStyle style, List<String> headers) {
        Row row = sheet.createRow(0);
        for (int i = 0; i < headers.size(); i++) {
            Cell cell = row.createCell(i);
            cell.setCellValue(headers.get(i));
            cell.setCellStyle(style);
        }
    }

    private static void writeRow(Sheet sheet, int rowIdx, List<String> values) {
        Row row = sheet.createRow(rowIdx);
        for (int i = 0; i < values.size(); i++) {
            row.createCell(i).setCellValue(values.get(i));
        }
    }

    private static void autoSize(Sheet sheet, int colCount) {
        for (int i = 0; i < colCount; i++) {
            sheet.autoSizeColumn(i);
            int max = 42 * 256;
            if (sheet.getColumnWidth(i) > max) {
                sheet.setColumnWidth(i, max);
            }
        }
    }

    private static List<Map<String, String>> readRows(Sheet sheet) {
        DataFormatter formatter = new DataFormatter();
        Row headerRow = sheet.getRow(0);
        if (headerRow == null) return List.of();

        List<String> headers = new ArrayList<>();
        for (int i = 0; i < headerRow.getLastCellNum(); i++) {
            headers.add(formatter.formatCellValue(headerRow.getCell(i)).trim().toLowerCase(Locale.ROOT));
        }

        List<Map<String, String>> rows = new ArrayList<>();
        for (int r = 1; r <= sheet.getLastRowNum(); r++) {
            Row row = sheet.getRow(r);
            if (row == null) continue;
            Map<String, String> map = new LinkedHashMap<>();
            boolean anyValue = false;
            for (int c = 0; c < headers.size(); c++) {
                String key = headers.get(c);
                if (key.isEmpty()) continue;
                String val = formatter.formatCellValue(row.getCell(c));
                if (val != null && !val.isBlank()) anyValue = true;
                map.put(key, val);
            }
            if (anyValue) rows.add(map);
        }
        return rows;
    }

    private static String nonNull(String value) {
        return value == null ? "" : value;
    }

    private static String trimOrNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String defaultIfBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private static int parsePort(String raw, int fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        try {
            int p = Integer.parseInt(raw.trim());
            return p >= 1 && p <= 65535 ? p : fallback;
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }
}
