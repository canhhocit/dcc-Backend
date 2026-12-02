package com.dcc.cicd.service;

import com.dcc.audit.service.AuditService;
import com.dcc.auth.security.AuthContext;
import com.dcc.cicd.client.JenkinsClient;
import com.dcc.cicd.dto.DeployMonitorDto;
import com.dcc.cicd.dto.DeployMonitorStatusDto;
import com.dcc.cicd.dto.DeployMonitorUpsertRequest;
import com.dcc.cicd.dto.JenkinsBuildTriggerResultDto;
import com.dcc.cicd.dto.JenkinsConnectionDto;
import com.dcc.cicd.dto.JenkinsConsoleDto;
import com.dcc.cicd.dto.JenkinsJobDto;
import com.dcc.cicd.dto.JenkinsTestRequest;
import com.dcc.cicd.dto.JenkinsTestResultDto;
import com.dcc.cicd.dto.JenkinsUpsertRequest;
import com.dcc.cicd.entity.DeployMonitorEntity;
import com.dcc.cicd.entity.JenkinsConnectionEntity;
import com.dcc.cicd.repository.DeployMonitorRepository;
import com.dcc.cicd.repository.JenkinsConnectionRepository;
import com.dcc.common.exception.ResourceNotFoundException;
import com.dcc.common.exception.ValidationException;
import com.dcc.environment.security.SecretCryptoService;
import com.dcc.environment.service.EnvironmentService;
import com.dcc.vm.dto.VmServiceDetailDto;
import com.dcc.vm.service.VmServiceManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
public class CicdService {

    private static final Pattern JOB_NAME_PATTERN = Pattern.compile("^[a-zA-Z0-9._/-]{1,128}$");

    private final JenkinsConnectionRepository jenkinsRepo;
    private final DeployMonitorRepository monitorRepo;
    private final SecretCryptoService cryptoService;
    private final JenkinsClient jenkinsClient;
    private final EnvironmentService environmentService;
    private final VmServiceManager vmServiceManager;
    private final AuditService auditService;

    public CicdService(
            JenkinsConnectionRepository jenkinsRepo,
            DeployMonitorRepository monitorRepo,
            SecretCryptoService cryptoService,
            JenkinsClient jenkinsClient,
            EnvironmentService environmentService,
            VmServiceManager vmServiceManager,
            AuditService auditService
    ) {
        this.jenkinsRepo = jenkinsRepo;
        this.monitorRepo = monitorRepo;
        this.cryptoService = cryptoService;
        this.jenkinsClient = jenkinsClient;
        this.environmentService = environmentService;
        this.vmServiceManager = vmServiceManager;
        this.auditService = auditService;
    }

    @Transactional(readOnly = true)
    public List<JenkinsConnectionDto> listJenkinsConnections() {
        String userId = AuthContext.currentUserId();
        List<JenkinsConnectionEntity> list = userId != null
                ? jenkinsRepo.findAllByUserIdOrderByNameAsc(userId)
                : jenkinsRepo.findAllByOrderByNameAsc();
        return list.stream().map(this::toDto).toList();
    }

    @Transactional(readOnly = true)
    public JenkinsTestResultDto testJenkinsConnection(JenkinsTestRequest req) {
        if (req == null) {
            throw new ValidationException("Jenkins test request body is required");
        }
        JenkinsConnectionEntity existing = null;
        if (req.connectionId() != null && !req.connectionId().isBlank()) {
            existing = requireJenkins(req.connectionId());
        }
        String baseUrl = validateHttpUrl(firstNonBlank(req.baseUrl(), existing != null ? existing.getBaseUrl() : null), "Jenkins URL");
        String username = requireNonBlank(firstNonBlank(req.username(), existing != null ? existing.getUsername() : null), "Jenkins username is required");
        String token = (req.apiToken() != null && !req.apiToken().isBlank())
                ? req.apiToken().trim()
                : (existing != null ? cryptoService.decrypt(existing.getEncryptedToken()) : null);
        if (token == null || token.isBlank()) {
            throw new ValidationException("Jenkins API token is required");
        }
        boolean insecureTls = req.insecureTls() != null ? req.insecureTls() : (existing != null && existing.isInsecureTls());
        return jenkinsClient.testConnection(baseUrl, username, token, insecureTls);
    }

    @Transactional
    public JenkinsConnectionDto createJenkinsConnection(JenkinsUpsertRequest req) {
        if (req == null) {
            throw new ValidationException("Jenkins connection body is required");
        }
        String userId = AuthContext.currentUserId();
        String name = requireNonBlank(req.name(), "Connection name is required");
        boolean exists = userId != null
                ? jenkinsRepo.existsByUserIdAndNameIgnoreCase(userId, name)
                : jenkinsRepo.existsByNameIgnoreCase(name);
        if (exists) {
            throw new ValidationException("A Jenkins connection named '" + name + "' already exists");
        }
        String baseUrl = validateHttpUrl(req.baseUrl(), "Jenkins URL");
        String username = requireNonBlank(req.username(), "Jenkins username is required");
        String token = requireNonBlank(req.apiToken(), "Jenkins API token is required");

        String now = Instant.now().toString();
        JenkinsConnectionEntity entity = new JenkinsConnectionEntity();
        entity.setId(UUID.randomUUID().toString());
        entity.setUserId(userId);
        entity.setName(name);
        entity.setBaseUrl(baseUrl);
        entity.setUsername(username);
        entity.setEncryptedToken(cryptoService.encrypt(token));
        entity.setInsecureTls(Boolean.TRUE.equals(req.insecureTls()));
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);

        JenkinsConnectionEntity saved = jenkinsRepo.save(entity);
        auditService.record("JENKINS_CREATE", "JENKINS", saved.getId(), "SUCCESS",
                "Added Jenkins connection '" + saved.getName() + "' (" + saved.getBaseUrl() + ")");
        return toDto(saved);
    }

    @Transactional
    public JenkinsConnectionDto updateJenkinsConnection(String id, JenkinsUpsertRequest req) {
        if (req == null) {
            throw new ValidationException("Jenkins connection body is required");
        }
        JenkinsConnectionEntity entity = requireJenkins(id);
        String userId = AuthContext.currentUserId();
        String name = requireNonBlank(req.name(), "Connection name is required");
        boolean exists = userId != null
                ? jenkinsRepo.existsByUserIdAndNameIgnoreCaseAndIdNot(userId, name, entity.getId())
                : jenkinsRepo.existsByNameIgnoreCaseAndIdNot(name, entity.getId());
        if (exists) {
            throw new ValidationException("A Jenkins connection named '" + name + "' already exists");
        }
        String baseUrl = validateHttpUrl(req.baseUrl(), "Jenkins URL");
        String username = requireNonBlank(req.username(), "Jenkins username is required");

        entity.setName(name);
        entity.setBaseUrl(baseUrl);
        entity.setUsername(username);
        if (req.apiToken() != null && !req.apiToken().isBlank()) {
            entity.setEncryptedToken(cryptoService.encrypt(req.apiToken().trim()));
        }
        if (req.insecureTls() != null) {
            entity.setInsecureTls(req.insecureTls());
        }
        entity.setUpdatedAt(Instant.now().toString());

        JenkinsConnectionEntity saved = jenkinsRepo.save(entity);
        auditService.record("JENKINS_UPDATE", "JENKINS", saved.getId(), "SUCCESS",
                "Updated Jenkins connection '" + saved.getName() + "'");
        return toDto(saved);
    }

    @Transactional
    public Map<String, Object> deleteJenkinsConnection(String id) {
        JenkinsConnectionEntity entity = requireJenkins(id);
        jenkinsRepo.delete(entity);
        auditService.record("JENKINS_DELETE", "JENKINS", entity.getId(), "SUCCESS",
                "Deleted Jenkins connection '" + entity.getName() + "'");
        return Map.of("id", entity.getId(), "deleted", true, "message", "Deleted Jenkins connection '" + entity.getName() + "'");
    }

    @Transactional(readOnly = true)
    public List<JenkinsJobDto> listJobs(String connectionId) {
        JenkinsConnectionEntity conn = requireJenkins(connectionId);
        return jenkinsClient.listJobs(conn.getBaseUrl(), conn.getUsername(),
                cryptoService.decrypt(conn.getEncryptedToken()), conn.isInsecureTls());
    }

    @Transactional(readOnly = true)
    public JenkinsConsoleDto getBuildConsole(String connectionId, String jobName, int buildNumber, long startOffset) {
        String validJob = validateJobName(jobName);
        if (buildNumber < 1) {
            throw new ValidationException("Build number must be >= 1");
        }
        JenkinsConnectionEntity conn = requireJenkins(connectionId);
        return jenkinsClient.getBuildConsole(conn.getBaseUrl(), conn.getUsername(),
                cryptoService.decrypt(conn.getEncryptedToken()), conn.isInsecureTls(), validJob, buildNumber, startOffset);
    }

    @Transactional
    public JenkinsBuildTriggerResultDto triggerBuild(String connectionId, String jobName) {
        String validJob = validateJobName(jobName);
        JenkinsConnectionEntity conn = requireJenkins(connectionId);
        try {
            JenkinsBuildTriggerResultDto result = jenkinsClient.triggerBuild(
                    conn.getId(), conn.getBaseUrl(), conn.getUsername(),
                    cryptoService.decrypt(conn.getEncryptedToken()), conn.isInsecureTls(), validJob);
            auditService.record("JENKINS_BUILD_TRIGGER", "JENKINS_JOB", validJob, "SUCCESS",
                    "Triggered Jenkins build for '" + validJob + "' on " + conn.getName());
            return result;
        } catch (RuntimeException ex) {
            auditService.record("JENKINS_BUILD_TRIGGER", "JENKINS_JOB", validJob, "FAILED", ex.getMessage());
            throw ex;
        }
    }

    @Transactional(readOnly = true)
    public List<DeployMonitorDto> listMonitors() {
        String userId = AuthContext.currentUserId();
        List<DeployMonitorEntity> list = userId != null
                ? monitorRepo.findAllByUserIdOrderByNameAsc(userId)
                : monitorRepo.findAllByOrderByNameAsc();
        return list.stream().map(this::toMonitorDto).toList();
    }

    @Transactional
    public DeployMonitorDto createMonitor(DeployMonitorUpsertRequest req) {
        if (req == null) {
            throw new ValidationException("Deploy monitor request body is required");
        }
        String userId = AuthContext.currentUserId();
        String name = requireNonBlank(req.name(), "Monitor name is required");
        boolean exists = userId != null
                ? monitorRepo.existsByUserIdAndNameIgnoreCase(userId, name)
                : monitorRepo.existsByNameIgnoreCase(name);
        if (exists) {
            throw new ValidationException("A deploy monitor named '" + name + "' already exists");
        }
        JenkinsConnectionEntity conn = requireJenkins(req.jenkinsConnectionId());
        String jobName = validateJobName(req.jobName());
        String envId = blankToNull(req.environmentId());
        if (envId != null && !environmentService.isLocal(envId)) {
            environmentService.resolveRemoteEnvironment(envId);
        }
        String serviceName = blankToNull(req.serviceName());
        if (serviceName != null) {
            serviceName = vmServiceManager.validateUnitName(serviceName);
        }
        String healthUrl = blankToNull(req.healthUrl());
        if (healthUrl != null) {
            healthUrl = validateHttpUrl(healthUrl, "Health URL");
        }

        String now = Instant.now().toString();
        DeployMonitorEntity entity = new DeployMonitorEntity();
        entity.setId(UUID.randomUUID().toString());
        entity.setUserId(userId);
        entity.setName(name);
        entity.setJenkinsConnectionId(conn.getId());
        entity.setJobName(jobName);
        entity.setEnvironmentId(envId);
        entity.setServiceName(serviceName);
        entity.setHealthUrl(healthUrl);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);

        DeployMonitorEntity saved = monitorRepo.save(entity);
        auditService.record("DEPLOY_MONITOR_CREATE", "DEPLOY_MONITOR", saved.getId(), "SUCCESS",
                "Created deploy monitor '" + saved.getName() + "' for job '" + jobName + "'");
        return toMonitorDto(saved);
    }

    @Transactional
    public Map<String, Object> deleteMonitor(String id) {
        DeployMonitorEntity entity = requireMonitor(id);
        monitorRepo.delete(entity);
        auditService.record("DEPLOY_MONITOR_DELETE", "DEPLOY_MONITOR", entity.getId(), "SUCCESS",
                "Deleted deploy monitor '" + entity.getName() + "'");
        return Map.of("id", entity.getId(), "deleted", true, "message", "Deleted deploy monitor '" + entity.getName() + "'");
    }

    @Transactional(readOnly = true)
    public DeployMonitorStatusDto getMonitorStatus(String id) {
        DeployMonitorEntity monitor = requireMonitor(id);

        boolean jenkinsConnected = false;
        Integer buildNum = null;
        String buildResult = null;
        boolean building = false;
        Long buildTs = null;
        Long buildDuration = null;
        StringBuilder msg = new StringBuilder();

        try {
            JenkinsConnectionEntity conn = requireJenkins(monitor.getJenkinsConnectionId());
            JenkinsJobDto job = jenkinsClient.getJob(conn.getBaseUrl(), conn.getUsername(),
                    cryptoService.decrypt(conn.getEncryptedToken()), conn.isInsecureTls(), monitor.getJobName());
            jenkinsConnected = true;
            buildNum = job.lastBuildNumber();
            buildResult = job.lastBuildResult();
            building = job.lastBuildBuilding();
            buildTs = job.lastBuildTimestamp();
            buildDuration = job.lastBuildDurationMs();
        } catch (Exception ex) {
            msg.append("Jenkins check failed: ").append(ex.getMessage()).append(". ");
        }

        boolean serviceChecked = false;
        String serviceActiveState = null;
        String serviceSubState = null;
        String serviceActiveSince = null;
        if (monitor.getEnvironmentId() != null && !monitor.getEnvironmentId().isBlank()
                && monitor.getServiceName() != null && !monitor.getServiceName().isBlank()) {
            try {
                VmServiceDetailDto svc = vmServiceManager.getServiceDetail(monitor.getEnvironmentId(), monitor.getServiceName());
                serviceChecked = true;
                serviceActiveState = svc.activeState();
                serviceSubState = svc.subState();
                serviceActiveSince = svc.activeEnterTimestamp();
            } catch (Exception ex) {
                serviceChecked = true;
                serviceActiveState = "unreachable";
                msg.append("VM service check failed: ").append(ex.getMessage()).append(". ");
            }
        }

        JenkinsClient.HealthProbeResult health = jenkinsClient.probeHttpHealth(monitor.getHealthUrl());

        String overall;
        if (building) {
            overall = "BUILDING";
        } else if (!jenkinsConnected || "FAILURE".equalsIgnoreCase(buildResult) || "ABORTED".equalsIgnoreCase(buildResult)) {
            overall = "FAILED";
        } else if (serviceChecked && !"active".equalsIgnoreCase(serviceActiveState)) {
            overall = "DEGRADED";
        } else if (health.checked() && !health.healthy()) {
            overall = "DEGRADED";
        } else if ("SUCCESS".equalsIgnoreCase(buildResult)) {
            overall = "HEALTHY";
        } else {
            overall = "UNKNOWN";
        }

        return new DeployMonitorStatusDto(
                monitor.getId(),
                monitor.getName(),
                monitor.getJobName(),
                jenkinsConnected,
                buildNum,
                buildResult,
                building,
                buildTs,
                buildDuration,
                serviceChecked,
                monitor.getServiceName(),
                serviceActiveState,
                serviceSubState,
                serviceActiveSince,
                health.checked(),
                health.statusCode(),
                health.healthy(),
                health.latencyMs(),
                health.bodySnippet(),
                overall,
                Instant.now().toString(),
                msg.length() > 0 ? msg.toString().trim() : "Status verified"
        );
    }

    private JenkinsConnectionEntity requireJenkins(String id) {
        if (id == null || id.isBlank()) {
            throw new ValidationException("Jenkins connection ID is required");
        }
        JenkinsConnectionEntity entity = jenkinsRepo.findById(id.trim())
                .orElseThrow(() -> new ResourceNotFoundException("Jenkins connection not found: " + id));
        String userId = AuthContext.currentUserId();
        if (userId != null && !userId.equals(entity.getUserId())) {
            throw new ResourceNotFoundException("Jenkins connection not found: " + id);
        }
        return entity;
    }

    private DeployMonitorEntity requireMonitor(String id) {
        if (id == null || id.isBlank()) {
            throw new ValidationException("Deploy monitor ID is required");
        }
        DeployMonitorEntity entity = monitorRepo.findById(id.trim())
                .orElseThrow(() -> new ResourceNotFoundException("Deploy monitor not found: " + id));
        String userId = AuthContext.currentUserId();
        if (userId != null && !userId.equals(entity.getUserId())) {
            throw new ResourceNotFoundException("Deploy monitor not found: " + id);
        }
        return entity;
    }

    private JenkinsConnectionDto toDto(JenkinsConnectionEntity e) {
        return new JenkinsConnectionDto(
                e.getId(), e.getName(), e.getBaseUrl(), e.getUsername(), e.isInsecureTls(),
                e.getEncryptedToken() != null && !e.getEncryptedToken().isBlank(),
                e.getCreatedAt(), e.getUpdatedAt()
        );
    }

    private DeployMonitorDto toMonitorDto(DeployMonitorEntity e) {
        return new DeployMonitorDto(
                e.getId(), e.getName(), e.getJenkinsConnectionId(), e.getJobName(),
                e.getEnvironmentId(), e.getServiceName(), e.getHealthUrl(),
                e.getCreatedAt(), e.getUpdatedAt()
        );
    }

    private static String validateJobName(String raw) {
        String name = requireNonBlank(raw, "Jenkins job name is required");
        if (name.contains("..") || !JOB_NAME_PATTERN.matcher(name).matches()) {
            throw new ValidationException("Invalid Jenkins job name: " + name);
        }
        return name;
    }

    private static String validateHttpUrl(String raw, String label) {
        String val = requireNonBlank(raw, label + " is required");
        try {
            URI uri = URI.create(val);
            String scheme = uri.getScheme();
            if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) || uri.getHost() == null) {
                throw new ValidationException(label + " must be a valid http:// or https:// URL");
            }
            return val;
        } catch (IllegalArgumentException ex) {
            throw new ValidationException(label + " must be a valid http:// or https:// URL");
        }
    }

    private static String requireNonBlank(String value, String msg) {
        if (value == null || value.isBlank()) {
            throw new ValidationException(msg);
        }
        return value.trim();
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) return a.trim();
        return (b != null && !b.isBlank()) ? b.trim() : null;
    }

    private static String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }
}
