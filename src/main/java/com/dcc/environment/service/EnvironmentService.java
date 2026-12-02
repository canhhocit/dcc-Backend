package com.dcc.environment.service;

import com.dcc.audit.service.AuditService;
import com.dcc.auth.security.AuthContext;
import com.dcc.common.exception.DccException;
import com.dcc.common.exception.ResourceNotFoundException;
import com.dcc.common.exception.SshOperationException;
import com.dcc.common.exception.ValidationException;
import com.dcc.environment.dto.DiscoveredVmDto;
import com.dcc.environment.dto.EnvironmentDeleteResultDto;
import com.dcc.environment.dto.EnvironmentDto;
import com.dcc.environment.dto.EnvironmentTestRequest;
import com.dcc.environment.dto.EnvironmentTestResultDto;
import com.dcc.environment.dto.EnvironmentUpsertRequest;
import com.dcc.environment.dto.ImportDiscoveredVmRequest;
import com.dcc.environment.dto.VmTelemetryDto;
import com.dcc.environment.entity.RemoteEnvironmentEntity;
import com.dcc.environment.event.EnvironmentChangedEvent;
import com.dcc.environment.repository.RemoteEnvironmentRepository;
import com.dcc.environment.security.SecretCryptoService;
import com.dcc.environment.ssh.SshAuthType;
import com.dcc.environment.ssh.SshClientService;
import com.dcc.environment.ssh.SshCommandResult;
import com.dcc.environment.ssh.SshConnectionSpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
public class EnvironmentService {

    public static final String LOCAL_ENV_ID = EnvironmentDto.LOCAL_ID;
    public static final String REMOTE_TYPE_SSH_LINUX = "SSH_LINUX";

    private static final Pattern HOST_PATTERN = Pattern.compile("^[a-zA-Z0-9._:-]{1,255}$");
    private static final Pattern USERNAME_PATTERN = Pattern.compile("^[a-zA-Z0-9._-]{1,64}$");

    private static final String TEST_PROBE_COMMAND =
            "printf 'HOSTNAME=%s\\n' \"$(hostname 2>/dev/null || uname -n)\"; " +
            "OS_NAME=$(grep -m1 '^PRETTY_NAME=' /etc/os-release 2>/dev/null | cut -d= -f2- | tr -d '\"'); " +
            "printf 'OS_NAME=%s\\n' \"$OS_NAME\"; " +
            "printf 'KERNEL=%s\\n' \"$(uname -r 2>/dev/null)\"; " +
            "DOCKER_VER=$(docker version --format '{{.Server.Version}}' 2>/dev/null || true); " +
            "printf 'DOCKER_VERSION=%s\\n' \"$DOCKER_VER\"";

    private final RemoteEnvironmentRepository repository;
    private final SecretCryptoService cryptoService;
    private final SshClientService sshClientService;
    private final AuditService auditService;
    private final ApplicationEventPublisher eventPublisher;
    private final Duration commandTimeout;

    public EnvironmentService(
            RemoteEnvironmentRepository repository,
            SecretCryptoService cryptoService,
            SshClientService sshClientService,
            AuditService auditService,
            ApplicationEventPublisher eventPublisher,
            @Value("${dcc.ssh.command-timeout-seconds:15}") int commandTimeoutSeconds
    ) {
        this.repository = repository;
        this.cryptoService = cryptoService;
        this.sshClientService = sshClientService;
        this.auditService = auditService;
        this.eventPublisher = eventPublisher;
        this.commandTimeout = Duration.ofSeconds(Math.max(5, commandTimeoutSeconds));
    }

    public boolean isLocal(String envId) {
        return envId == null || envId.isBlank() || LOCAL_ENV_ID.equalsIgnoreCase(envId.trim());
    }

    public void ensureLocalAllowed() {
        if (!AuthContext.isAdmin()) {
            throw new DccException(HttpStatus.FORBIDDEN, "LOCAL_ACCESS_DENIED",
                    "Local host access is restricted to administrators. Please add your own remote server.");
        }
    }

    private RemoteEnvironmentEntity requireOwnedEntity(String envId) {
        String trimmedId = envId == null ? "" : envId.trim();
        RemoteEnvironmentEntity entity = repository.findById(trimmedId)
                .orElseThrow(() -> new ResourceNotFoundException("Remote environment not found: " + trimmedId));
        String userId = AuthContext.currentUserId();
        if (userId != null && !userId.equals(entity.getUserId())) {
            throw new ResourceNotFoundException("Remote environment not found: " + trimmedId);
        }
        return entity;
    }

    @Transactional(readOnly = true)
    public List<EnvironmentDto> listEnvironments() {
        List<EnvironmentDto> result = new ArrayList<>();
        if (AuthContext.isAdmin()) {
            result.add(EnvironmentDto.local());
        }
        String userId = AuthContext.currentUserId();
        List<RemoteEnvironmentEntity> entities = userId != null
                ? repository.findAllByUserIdOrderByNameAsc(userId)
                : repository.findAllByOrderByNameAsc();
        for (RemoteEnvironmentEntity entity : entities) {
            result.add(toDto(entity));
        }
        return result;
    }

    @Transactional(readOnly = true)
    public ResolvedRemoteEnvironment resolveRemoteEnvironment(String envId) {
        if (isLocal(envId)) {
            throw new ValidationException("Expected a remote environment ID, got 'local'");
        }
        RemoteEnvironmentEntity entity = requireOwnedEntity(envId);

        SshAuthType authType = SshAuthType.parseRemoteAuthType(entity.getAuthType());
        String decryptedSecret = cryptoService.decrypt(entity.getEncryptedSecret());
        String decryptedPassphrase = cryptoService.decrypt(entity.getEncryptedPassphrase());
        SshConnectionSpec jumpSpec = resolveJumpHostSpec(entity.getJumpEnvId(), entity.getId());

        SshConnectionSpec spec = new SshConnectionSpec(
                entity.getHost(),
                entity.getPort(),
                entity.getUsername(),
                authType,
                entity.getKeyPath(),
                decryptedSecret,
                decryptedPassphrase,
                entity.getHostFingerprint(),
                jumpSpec
        );
        return new ResolvedRemoteEnvironment(entity, spec);
    }

    @Transactional(readOnly = true)
    public EnvironmentTestResultDto testConnection(EnvironmentTestRequest request) {
        if (request == null) {
            throw new ValidationException("Connection test request body must not be empty");
        }

        RemoteEnvironmentEntity existing = null;
        if (request.environmentId() != null && !request.environmentId().isBlank()) {
            String envId = request.environmentId().trim();
            if (LOCAL_ENV_ID.equalsIgnoreCase(envId)) {
                throw new ValidationException("Local environment does not require SSH connection testing");
            }
            existing = requireOwnedEntity(envId);
        }

        String host = firstNonBlank(request.host(), existing != null ? existing.getHost() : null);
        Integer port = request.port() != null ? request.port() : (existing != null ? existing.getPort() : 22);
        String username = firstNonBlank(request.username(), existing != null ? existing.getUsername() : null);
        String rawAuthType = firstNonBlank(request.authType(), existing != null ? existing.getAuthType() : null);
        String keyPath = firstNonBlank(request.keyPath(), existing != null ? existing.getKeyPath() : null);
        String hostFingerprint = firstNonBlank(request.hostFingerprint(), existing != null ? existing.getHostFingerprint() : null);
        String jumpEnvId = request.jumpEnvId() != null
                ? blankToNull(request.jumpEnvId())
                : (existing != null ? existing.getJumpEnvId() : null);

        validateHostPortUser(host, port, username);
        SshAuthType authType = SshAuthType.parseRemoteAuthType(rawAuthType);

        String secret = notEmpty(request.secret())
                ? request.secret()
                : (existing != null ? cryptoService.decrypt(existing.getEncryptedSecret()) : null);
        String passphrase = notEmpty(request.passphrase())
                ? request.passphrase()
                : (existing != null ? cryptoService.decrypt(existing.getEncryptedPassphrase()) : null);

        validateAuthInputs(authType, keyPath, secret);
        SshConnectionSpec jumpSpec = resolveJumpHostSpec(jumpEnvId, existing != null ? existing.getId() : null);

        SshConnectionSpec spec = new SshConnectionSpec(
                host.trim(),
                port,
                username.trim(),
                authType,
                keyPath != null ? keyPath.trim() : null,
                secret,
                passphrase,
                hostFingerprint != null ? hostFingerprint.trim() : null,
                jumpSpec
        );

        long startNanos = System.nanoTime();
        try {
            SshCommandResult result = sshClientService.exec(spec, TEST_PROBE_COMMAND, commandTimeout);
            long latencyMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);

            if (result.timedOut()) {
                return new EnvironmentTestResultDto(
                        false, null, null, null, false, null, result.hostFingerprint(), latencyMs,
                        "SSH connection probe timed out after " + commandTimeout.toSeconds() + "s"
                );
            }

            Map<String, String> kv = parseKeyValueOutput(result.stdout());
            String hostname = blankToNull(kv.get("HOSTNAME"));
            String osName = blankToNull(kv.get("OS_NAME"));
            String kernel = blankToNull(kv.get("KERNEL"));
            String dockerVersion = blankToNull(kv.get("DOCKER_VERSION"));
            boolean dockerAvailable = dockerVersion != null;

            String msg = dockerAvailable
                    ? "Connected to " + (hostname != null ? hostname : spec.host()) + " (Docker " + dockerVersion + ")"
                    : "Connected to " + (hostname != null ? hostname : spec.host()) + " (Docker not detected or inaccessible)";

            return new EnvironmentTestResultDto(
                    true,
                    hostname,
                    osName,
                    kernel,
                    dockerAvailable,
                    dockerVersion,
                    result.hostFingerprint(),
                    latencyMs,
                    msg
            );
        } catch (ValidationException ex) {
            // Propagate HOST_KEY_MISMATCH and validation errors
            throw ex;
        } catch (SshOperationException ex) {
            long latencyMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
            return new EnvironmentTestResultDto(
                    false, null, null, null, false, null, null, latencyMs, ex.getMessage()
            );
        }
    }

    @Transactional
    public EnvironmentDto createEnvironment(EnvironmentUpsertRequest request) {
        if (request == null) {
            throw new ValidationException("Environment request body must not be empty");
        }

        String userId = AuthContext.currentUserId();
        String name = validateName(request.name());
        if (LOCAL_ENV_ID.equalsIgnoreCase(name)) {
            throw new ValidationException("Environment name 'local' is reserved");
        }
        boolean exists = userId != null
                ? repository.existsByUserIdAndNameIgnoreCase(userId, name)
                : repository.existsByNameIgnoreCase(name);
        if (exists) {
            throw new ValidationException("An environment with name '" + name + "' already exists");
        }

        String host = requireNonBlank(request.host(), "Host is required");
        int port = request.port() != null ? request.port() : 22;
        String username = requireNonBlank(request.username(), "Username is required");
        validateHostPortUser(host, port, username);

        SshAuthType authType = SshAuthType.parseRemoteAuthType(request.authType());
        String keyPath = blankToNull(request.keyPath());
        String secret = notEmpty(request.secret()) ? request.secret() : null;
        String passphrase = notEmpty(request.passphrase()) ? request.passphrase() : null;
        validateAuthInputs(authType, keyPath, secret);

        String jumpEnvId = validateJumpEnvId(request.jumpEnvId(), null);

        String now = Instant.now().toString();
        RemoteEnvironmentEntity entity = new RemoteEnvironmentEntity();
        entity.setId(UUID.randomUUID().toString());
        entity.setUserId(userId);
        entity.setName(name);
        entity.setType(REMOTE_TYPE_SSH_LINUX);
        entity.setHost(host.trim());
        entity.setPort(port);
        entity.setUsername(username.trim());
        entity.setAuthType(authType.name());
        entity.setKeyPath(authType == SshAuthType.KEY_PATH ? keyPath : null);
        entity.setEncryptedSecret(authType == SshAuthType.KEY_PATH ? null : cryptoService.encrypt(secret));
        entity.setEncryptedPassphrase(passphrase != null ? cryptoService.encrypt(passphrase) : null);
        entity.setHostFingerprint(blankToNull(request.hostFingerprint()));
        entity.setDockerEnabled(request.dockerEnabled() == null || request.dockerEnabled());
        entity.setJumpEnvId(jumpEnvId);
        entity.setPinnedServices(serializePinnedServices(request.pinnedServices()));
        entity.setHealthCheckUrl(validateOptionalHttpUrl(request.healthCheckUrl()));
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);

        RemoteEnvironmentEntity saved = repository.save(entity);
        auditService.record(
                "ENVIRONMENT_CREATE",
                "ENVIRONMENT",
                saved.getId(),
                "SUCCESS",
                "Created remote SSH environment '" + saved.getName() + "' (" + saved.getHost() + ":" + saved.getPort() + ")"
        );
        return toDto(saved);
    }

    @Transactional
    public EnvironmentDto updateEnvironment(String id, EnvironmentUpsertRequest request) {
        if (isLocal(id)) {
            throw new ValidationException("The built-in local environment cannot be modified");
        }
        if (request == null) {
            throw new ValidationException("Environment request body must not be empty");
        }

        String trimmedId = id.trim();
        RemoteEnvironmentEntity entity = requireOwnedEntity(trimmedId);
        String userId = AuthContext.currentUserId();

        String name = validateName(request.name());
        if (LOCAL_ENV_ID.equalsIgnoreCase(name)) {
            throw new ValidationException("Environment name 'local' is reserved");
        }
        boolean exists = userId != null
                ? repository.existsByUserIdAndNameIgnoreCaseAndIdNot(userId, name, trimmedId)
                : repository.existsByNameIgnoreCaseAndIdNot(name, trimmedId);
        if (exists) {
            throw new ValidationException("An environment with name '" + name + "' already exists");
        }

        String host = requireNonBlank(request.host(), "Host is required");
        int port = request.port() != null ? request.port() : entity.getPort();
        String username = requireNonBlank(request.username(), "Username is required");
        validateHostPortUser(host, port, username);

        SshAuthType authType = SshAuthType.parseRemoteAuthType(request.authType());
        String keyPath = blankToNull(request.keyPath());

        // Preserve existing encrypted secret/passphrase if omitted/blank on update
        String newEncryptedSecret;
        if (authType == SshAuthType.KEY_PATH) {
            if (keyPath == null) {
                throw new ValidationException("SSH key path is required for KEY_PATH authentication");
            }
            newEncryptedSecret = null;
        } else if (notEmpty(request.secret())) {
            newEncryptedSecret = cryptoService.encrypt(request.secret());
        } else if (entity.getEncryptedSecret() != null && !entity.getEncryptedSecret().isBlank()
                && authType.name().equalsIgnoreCase(entity.getAuthType())) {
            newEncryptedSecret = entity.getEncryptedSecret();
        } else {
            throw new ValidationException(
                    authType == SshAuthType.PASSWORD
                            ? "SSH password is required for PASSWORD authentication"
                            : "SSH private key content is required for PRIVATE_KEY authentication"
            );
        }

        String newEncryptedPassphrase;
        if (authType == SshAuthType.PASSWORD) {
            newEncryptedPassphrase = null;
        } else if (notEmpty(request.passphrase())) {
            newEncryptedPassphrase = cryptoService.encrypt(request.passphrase());
        } else {
            newEncryptedPassphrase = entity.getEncryptedPassphrase();
        }

        entity.setName(name);
        entity.setHost(host.trim());
        entity.setPort(port);
        entity.setUsername(username.trim());
        entity.setAuthType(authType.name());
        entity.setKeyPath(authType == SshAuthType.KEY_PATH ? keyPath : null);
        entity.setEncryptedSecret(newEncryptedSecret);
        entity.setEncryptedPassphrase(newEncryptedPassphrase);
        if (request.hostFingerprint() != null) {
            entity.setHostFingerprint(blankToNull(request.hostFingerprint()));
        }
        if (request.dockerEnabled() != null) {
            entity.setDockerEnabled(request.dockerEnabled());
        }
        if (request.jumpEnvId() != null) {
            entity.setJumpEnvId(validateJumpEnvId(request.jumpEnvId(), trimmedId));
        }
        if (request.pinnedServices() != null) {
            entity.setPinnedServices(serializePinnedServices(request.pinnedServices()));
        }
        if (request.healthCheckUrl() != null) {
            entity.setHealthCheckUrl(validateOptionalHttpUrl(request.healthCheckUrl()));
        }
        entity.setUpdatedAt(Instant.now().toString());

        RemoteEnvironmentEntity saved = repository.save(entity);
        eventPublisher.publishEvent(new EnvironmentChangedEvent(saved.getId(), EnvironmentChangedEvent.ChangeType.UPDATED));
        auditService.record(
                "ENVIRONMENT_UPDATE",
                "ENVIRONMENT",
                saved.getId(),
                "SUCCESS",
                "Updated remote SSH environment '" + saved.getName() + "' (" + saved.getHost() + ":" + saved.getPort() + ")"
        );
        return toDto(saved);
    }

    @Transactional
    public EnvironmentDeleteResultDto deleteEnvironment(String id) {
        if (isLocal(id)) {
            throw new ValidationException("The built-in local environment cannot be deleted");
        }
        String trimmedId = id.trim();
        RemoteEnvironmentEntity entity = requireOwnedEntity(trimmedId);

        repository.delete(entity);
        eventPublisher.publishEvent(new EnvironmentChangedEvent(trimmedId, EnvironmentChangedEvent.ChangeType.DELETED));
        auditService.record(
                "ENVIRONMENT_DELETE",
                "ENVIRONMENT",
                trimmedId,
                "SUCCESS",
                "Deleted remote SSH environment '" + entity.getName() + "'"
        );
        return new EnvironmentDeleteResultDto(
                trimmedId,
                true,
                "Remote environment '" + entity.getName() + "' deleted successfully"
        );
    }

    @Transactional
    public EnvironmentDto updatePinnedServices(String id, List<String> pinnedServices) {
        if (isLocal(id)) {
            throw new ValidationException("Pinned services customization applies to remote SSH servers");
        }
        RemoteEnvironmentEntity entity = requireOwnedEntity(id.trim());
        entity.setPinnedServices(serializePinnedServices(pinnedServices));
        entity.setUpdatedAt(Instant.now().toString());
        RemoteEnvironmentEntity saved = repository.save(entity);
        return toDto(saved);
    }

    @Transactional(readOnly = true)
    public List<DiscoveredVmDto> discoverVms(String hostEnvId) {
        ResolvedRemoteEnvironment hostEnv = resolveRemoteEnvironment(hostEnvId);
        String probeCmd =
                "if command -v virsh >/dev/null 2>&1; then " +
                "  echo '===PROVIDER===KVM/libvirt'; " +
                "  virsh list --all --name 2>/dev/null | while IFS= read -r vm; do " +
                "    [ -z \"$vm\" ] && continue; " +
                "    st=$(virsh domstate \"$vm\" 2>/dev/null | tr '\\n' ' ' | xargs); " +
                "    ip=$(virsh domifaddr \"$vm\" 2>/dev/null | awk '/ipv4/{print $4}' | cut -d/ -f1 | head -n1); " +
                "    [ -z \"$ip\" ] && ip=$(virsh domifaddr \"$vm\" --source arp 2>/dev/null | awk '/ipv4/{print $4}' | cut -d/ -f1 | head -n1); " +
                "    [ -z \"$ip\" ] && ip=$(getent hosts \"$vm\" 2>/dev/null | awk '{print $1}' | head -n1); " +
                "    printf '%s|%s|%s\\n' \"$vm\" \"$st\" \"$ip\"; " +
                "  done; " +
                "elif command -v lxc >/dev/null 2>&1; then " +
                "  echo '===PROVIDER===LXC'; " +
                "  lxc list --format csv -c ns4 2>/dev/null | sed 's/,/|/g'; " +
                "elif command -v qm >/dev/null 2>&1; then " +
                "  echo '===PROVIDER===Proxmox'; " +
                "  qm list 2>/dev/null | tail -n +2 | awk '{print $2 \"|\" $3 \"|\"}'; " +
                "else " +
                "  echo '===PROVIDER===NONE'; " +
                "fi";

        SshCommandResult res = sshClientService.exec(hostEnv.connectionSpec(), probeCmd, commandTimeout);
        if (res.timedOut()) {
            throw new SshOperationException("SSH_TIMEOUT", "Timed out discovering VMs on " + hostEnv.name());
        }

        String userId = AuthContext.currentUserId();
        List<RemoteEnvironmentEntity> existingAll = userId != null
                ? repository.findAllByUserIdOrderByNameAsc(userId)
                : repository.findAllByOrderByNameAsc();
        return parseDiscoveredVms(res.stdout(), hostEnv.id(), existingAll);
    }

    @Transactional(readOnly = true)
    public List<VmTelemetryDto> getVmTelemetry(String hostEnvId) {
        ResolvedRemoteEnvironment hostEnv = resolveRemoteEnvironment(hostEnvId);
        String cmd =
                "HOST_MEM_KB=$(awk '/MemTotal/{print $2}' /proc/meminfo 2>/dev/null || echo 0); " +
                "echo \"HOST_MEM_KB=$HOST_MEM_KB\"; " +
                "if command -v virsh >/dev/null 2>&1; then " +
                "  virsh list --all --name 2>/dev/null | while IFS= read -r vm; do " +
                "    [ -z \"$vm\" ] && continue; " +
                "    info=$(virsh dominfo \"$vm\" 2>/dev/null); " +
                "    st=$(printf '%s\\n' \"$info\" | awk -F: '/^State:/{gsub(/^[ \\t]+|[ \\t]+$/, \"\", $2); print $2; exit}'); " +
                "    vcpu=$(printf '%s\\n' \"$info\" | awk -F: '/^CPU\\(s\\):/{gsub(/[^0-9]/, \"\", $2); print $2; exit}'); " +
                "    maxk=$(printf '%s\\n' \"$info\" | awk -F: '/^Max memory:/{gsub(/[^0-9]/, \"\", $2); print $2; exit}'); " +
                "    curk=$(printf '%s\\n' \"$info\" | awk -F: '/^Used memory:/{gsub(/[^0-9]/, \"\", $2); print $2; exit}'); " +
                "    pid=$(cat \"/run/libvirt/qemu/$vm.pid\" 2>/dev/null || cat \"/var/run/libvirt/qemu/$vm.pid\" 2>/dev/null || pgrep -f \"guest=$vm[, ]\" | head -n1); " +
                "    pcpu=''; rss=''; started=''; " +
                "    if [ -n \"$pid\" ] && [ -d \"/proc/$pid\" ]; then " +
                "      pstat=$(ps -p \"$pid\" -o pcpu=,rss=,lstart= 2>/dev/null); " +
                "      pcpu=$(printf '%s' \"$pstat\" | awk '{print $1}'); " +
                "      rss=$(printf '%s' \"$pstat\" | awk '{print $2}'); " +
                "      started=$(printf '%s' \"$pstat\" | awk '{print $4 \" \" $5 \" \" substr($6,1,5)}'); " +
                "    fi; " +
                "    printf 'VM|%s|%s|%s|%s|%s|%s|%s|%s|%s\\n' \"$vm\" \"$st\" \"$pid\" \"$vcpu\" \"$rss\" \"$curk\" \"$maxk\" \"$pcpu\" \"$started\"; " +
                "  done; " +
                "fi";

        SshCommandResult res = sshClientService.exec(hostEnv.connectionSpec(), cmd, commandTimeout);
        if (res.timedOut()) {
            throw new SshOperationException("SSH_TIMEOUT", "Timed out reading VM telemetry on " + hostEnv.name());
        }

        String userId = AuthContext.currentUserId();
        List<RemoteEnvironmentEntity> existingAll = userId != null
                ? repository.findAllByUserIdOrderByNameAsc(userId)
                : repository.findAllByOrderByNameAsc();
        Map<String, String> envIdByName = new HashMap<>();
        for (RemoteEnvironmentEntity env : existingAll) {
            if (hostEnv.id().equals(env.getJumpEnvId())) {
                envIdByName.put(env.getName().toLowerCase(Locale.ROOT), env.getId());
            }
        }
        return parseVmTelemetry(res.stdout(), envIdByName);
    }

    @Transactional
    public EnvironmentDto importDiscoveredVm(String hostEnvId, ImportDiscoveredVmRequest request) {
        if (request == null) {
            throw new ValidationException("Import VM request body is required");
        }
        ResolvedRemoteEnvironment jumpEnv = resolveRemoteEnvironment(hostEnvId);
        RemoteEnvironmentEntity jumpEntity = jumpEnv.entity();

        String userId = AuthContext.currentUserId();
        String name = validateName(request.name());
        if (LOCAL_ENV_ID.equalsIgnoreCase(name)) {
            throw new ValidationException("Environment name 'local' is reserved");
        }
        boolean exists = userId != null
                ? repository.existsByUserIdAndNameIgnoreCase(userId, name)
                : repository.existsByNameIgnoreCase(name);
        if (exists) {
            throw new ValidationException("An environment with name '" + name + "' already exists");
        }
        String host = requireNonBlank(request.host(), "VM IP or hostname is required");
        int port = request.port() != null ? request.port() : 22;

        boolean inherit = request.inheritCredentials() == null || request.inheritCredentials();
        String username;
        SshAuthType authType;
        String keyPath;
        String encryptedSecret;
        String encryptedPassphrase;

        if (inherit) {
            username = jumpEntity.getUsername();
            authType = SshAuthType.parseRemoteAuthType(jumpEntity.getAuthType());
            keyPath = jumpEntity.getKeyPath();
            encryptedSecret = jumpEntity.getEncryptedSecret();
            encryptedPassphrase = jumpEntity.getEncryptedPassphrase();
        } else {
            username = requireNonBlank(request.username(), "Username is required");
            authType = SshAuthType.parseRemoteAuthType(request.authType());
            keyPath = blankToNull(request.keyPath());
            String secret = notEmpty(request.secret()) ? request.secret() : null;
            String passphrase = notEmpty(request.passphrase()) ? request.passphrase() : null;
            validateAuthInputs(authType, keyPath, secret);
            encryptedSecret = authType == SshAuthType.KEY_PATH ? null : cryptoService.encrypt(secret);
            encryptedPassphrase = passphrase != null ? cryptoService.encrypt(passphrase) : null;
        }
        validateHostPortUser(host, port, username);

        String now = Instant.now().toString();
        RemoteEnvironmentEntity entity = new RemoteEnvironmentEntity();
        entity.setId(UUID.randomUUID().toString());
        entity.setUserId(userId);
        entity.setName(name);
        entity.setType(REMOTE_TYPE_SSH_LINUX);
        entity.setHost(host.trim());
        entity.setPort(port);
        entity.setUsername(username);
        entity.setAuthType(authType.name());
        entity.setKeyPath(authType == SshAuthType.KEY_PATH ? keyPath : null);
        entity.setEncryptedSecret(encryptedSecret);
        entity.setEncryptedPassphrase(encryptedPassphrase);
        entity.setHostFingerprint(null);
        entity.setDockerEnabled(request.dockerEnabled() != null && request.dockerEnabled());
        entity.setJumpEnvId(jumpEntity.getId());
        entity.setPinnedServices(serializePinnedServices(request.pinnedServices()));
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);

        RemoteEnvironmentEntity saved = repository.save(entity);
        auditService.record(
                "ENVIRONMENT_CREATE",
                "ENVIRONMENT",
                saved.getId(),
                "SUCCESS",
                "Imported VM '" + saved.getName() + "' (" + saved.getHost() + ") via jump host '" + jumpEntity.getName() + "'"
        );
        return toDto(saved);
    }

    private static List<VmTelemetryDto> parseVmTelemetry(String stdout, Map<String, String> envIdByName) {
        List<VmTelemetryDto> list = new ArrayList<>();
        if (stdout == null || stdout.isBlank()) return list;
        long hostMemKb = 0L;
        for (String rawLine : stdout.split("\\R")) {
            String line = rawLine.trim();
            if (line.startsWith("HOST_MEM_KB=")) {
                Long parsed = parseLongOrNull(line.substring("HOST_MEM_KB=".length()));
                hostMemKb = parsed != null ? parsed : 0L;
                continue;
            }
            if (!line.startsWith("VM|")) continue;
            String[] parts = line.split("\\|", -1);
            if (parts.length < 10) continue;
            String name = parts[1].trim();
            if (name.isEmpty()) continue;
            String state = parts[2].trim();
            String pid = parts[3].trim().isEmpty() ? null : parts[3].trim();
            Integer vcpus = parseIntOrNull(parts[4].trim());
            Long rssKb = parseLongOrNull(parts[5].trim());
            Long curKb = parseLongOrNull(parts[6].trim());
            Long maxKb = parseLongOrNull(parts[7].trim());
            Double cpuPct = parseDoubleOrNull(parts[8].trim());
            String startedAt = parts[9].trim().isEmpty() ? null : parts[9].trim();

            Long rssBytes = rssKb != null ? rssKb * 1024L : null;
            Double rssPct = (rssKb != null && hostMemKb > 0)
                    ? Math.round((rssKb * 1000.0) / hostMemKb) / 10.0
                    : null;
            Long curBytes = curKb != null ? curKb * 1024L : null;
            Long maxBytes = maxKb != null ? maxKb * 1024L : null;

            list.add(new VmTelemetryDto(
                    name, state, pid, vcpus, rssBytes, rssPct, curBytes, maxBytes, cpuPct, startedAt,
                    envIdByName.get(name.toLowerCase(Locale.ROOT))
            ));
        }
        return list;
    }

    private static Integer parseIntOrNull(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try { return Integer.parseInt(raw); } catch (NumberFormatException ex) { return null; }
    }

    private static Long parseLongOrNull(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try { return Long.parseLong(raw); } catch (NumberFormatException ex) { return null; }
    }

    private static Double parseDoubleOrNull(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try { return Double.parseDouble(raw); } catch (NumberFormatException ex) { return null; }
    }

    static List<DiscoveredVmDto> parseDiscoveredVms(String stdout, String jumpEnvId, List<RemoteEnvironmentEntity> existing) {
        List<DiscoveredVmDto> list = new ArrayList<>();
        if (stdout == null || stdout.isBlank()) {
            return list;
        }
        String provider = "KVM/libvirt";
        for (String raw : stdout.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("===PROVIDER===")) {
                provider = line.substring("===PROVIDER===".length()).trim();
                if ("NONE".equals(provider)) {
                    return List.of();
                }
                continue;
            }
            String[] parts = line.split("\\|", -1);
            String vmName = parts[0].trim();
            if (vmName.isEmpty()) continue;
            String state = parts.length > 1 ? parts[1].trim() : "unknown";
            String ip = parts.length > 2 ? parts[2].trim() : "";
            if (ip.contains(" ")) {
                ip = ip.split("\\s+")[0];
            }
            String finalIp = ip.isEmpty() ? null : ip;

            String existingId = null;
            for (RemoteEnvironmentEntity e : existing) {
                boolean sameJump = jumpEnvId.equals(e.getJumpEnvId());
                if (sameJump && (vmName.equalsIgnoreCase(e.getName()) || (finalIp != null && finalIp.equals(e.getHost())))) {
                    existingId = e.getId();
                    break;
                }
            }
            list.add(new DiscoveredVmDto(vmName, provider, state, finalIp, existingId != null, existingId));
        }
        return list;
    }

    private EnvironmentDto toDto(RemoteEnvironmentEntity entity) {
        return new EnvironmentDto(
                entity.getId(),
                entity.getName(),
                entity.getType(),
                entity.getHost(),
                entity.getPort(),
                entity.getUsername(),
                entity.getAuthType(),
                entity.getKeyPath(),
                entity.getHostFingerprint(),
                entity.isDockerEnabled(),
                entity.getJumpEnvId(),
                deserializePinnedServices(entity.getPinnedServices()),
                entity.getHealthCheckUrl(),
                entity.getEncryptedSecret() != null && !entity.getEncryptedSecret().isBlank(),
                entity.getEncryptedPassphrase() != null && !entity.getEncryptedPassphrase().isBlank(),
                false,
                entity.getCreatedAt(),
                entity.getUpdatedAt()
        );
    }

    private static String serializePinnedServices(List<String> services) {
        if (services == null || services.isEmpty()) {
            return null;
        }
        List<String> cleaned = new ArrayList<>();
        for (String s : services) {
            if (s != null && !s.isBlank()) {
                String t = s.trim();
                if (t.matches("^[a-zA-Z0-9_.@-]{1,128}$") && !cleaned.contains(t)) {
                    cleaned.add(t);
                }
            }
        }
        return cleaned.isEmpty() ? null : String.join(",", cleaned);
    }

    private static List<String> deserializePinnedServices(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        List<String> list = new ArrayList<>();
        for (String part : raw.split(",")) {
            if (!part.isBlank()) {
                list.add(part.trim());
            }
        }
        return list;
    }

    private static String validateOptionalHttpUrl(String raw) {
        String val = blankToNull(raw);
        if (val == null) {
            return null;
        }
        try {
            java.net.URI uri = java.net.URI.create(val);
            String scheme = uri.getScheme();
            if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) || uri.getHost() == null) {
                throw new ValidationException("Health check URL must be a valid http:// or https:// URL");
            }
            return val;
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("Health check URL must be a valid http:// or https:// URL");
        }
    }

    private String validateJumpEnvId(String rawJumpEnvId, String selfId) {
        String jumpId = blankToNull(rawJumpEnvId);
        if (jumpId == null) {
            return null;
        }
        if (LOCAL_ENV_ID.equalsIgnoreCase(jumpId)) {
            throw new ValidationException("Local machine cannot be used as an SSH jump host");
        }
        if (selfId != null && selfId.equals(jumpId)) {
            throw new ValidationException("A server cannot reference itself as its own SSH jump host");
        }
        RemoteEnvironmentEntity jumpEntity = repository.findById(jumpId)
                .orElseThrow(() -> new ValidationException("SSH jump host not found: " + jumpId));
        String userId = AuthContext.currentUserId();
        if (userId != null && !userId.equals(jumpEntity.getUserId())) {
            throw new ValidationException("SSH jump host not found: " + jumpId);
        }
        if (jumpEntity.getJumpEnvId() != null && !jumpEntity.getJumpEnvId().isBlank()) {
            throw new ValidationException("Multi-hop SSH jump chains are not supported; pick a direct SSH server as jump host");
        }
        return jumpEntity.getId();
    }

    private SshConnectionSpec resolveJumpHostSpec(String jumpEnvId, String selfId) {
        String validatedJumpId = validateJumpEnvId(jumpEnvId, selfId);
        if (validatedJumpId == null) {
            return null;
        }
        RemoteEnvironmentEntity jumpEntity = repository.findById(validatedJumpId)
                .orElseThrow(() -> new ResourceNotFoundException("SSH jump host not found: " + validatedJumpId));
        SshAuthType authType = SshAuthType.parseRemoteAuthType(jumpEntity.getAuthType());
        return new SshConnectionSpec(
                jumpEntity.getHost(),
                jumpEntity.getPort(),
                jumpEntity.getUsername(),
                authType,
                jumpEntity.getKeyPath(),
                cryptoService.decrypt(jumpEntity.getEncryptedSecret()),
                cryptoService.decrypt(jumpEntity.getEncryptedPassphrase()),
                jumpEntity.getHostFingerprint(),
                null
        );
    }

    private String validateName(String rawName) {
        String name = requireNonBlank(rawName, "Environment name is required");
        if (name.length() > 80) {
            throw new ValidationException("Environment name must not exceed 80 characters");
        }
        return name;
    }

    private void validateHostPortUser(String host, Integer port, String username) {
        String safeHost = requireNonBlank(host, "Host is required");
        if (!HOST_PATTERN.matcher(safeHost).matches()) {
            throw new ValidationException("Invalid host or IP address format");
        }
        if (port == null || port < 1 || port > 65535) {
            throw new ValidationException("SSH port must be between 1 and 65535");
        }
        String safeUser = requireNonBlank(username, "Username is required");
        if (!USERNAME_PATTERN.matcher(safeUser).matches()) {
            throw new ValidationException("Invalid SSH username format");
        }
    }

    private void validateAuthInputs(SshAuthType authType, String keyPath, String secret) {
        switch (authType) {
            case PASSWORD -> {
                if (secret == null || secret.isEmpty()) {
                    throw new ValidationException("SSH password is required for PASSWORD authentication");
                }
            }
            case KEY_PATH -> {
                if (keyPath == null || keyPath.isBlank()) {
                    throw new ValidationException("SSH key path is required for KEY_PATH authentication");
                }
            }
            case PRIVATE_KEY -> {
                if (secret == null || secret.isBlank()) {
                    throw new ValidationException("SSH private key content is required for PRIVATE_KEY authentication");
                }
            }
            default -> throw new ValidationException("Unsupported SSH auth type: " + authType);
        }
    }

    private Map<String, String> parseKeyValueOutput(String output) {
        Map<String, String> map = new LinkedHashMap<>();
        if (output == null || output.isBlank()) {
            return map;
        }
        for (String line : output.split("\\r?\\n")) {
            int idx = line.indexOf('=');
            if (idx > 0) {
                String key = line.substring(0, idx).trim();
                String value = line.substring(idx + 1).trim();
                map.put(key, value);
            }
        }
        return map;
    }

    private static String requireNonBlank(String value, String errorMessage) {
        if (value == null || value.isBlank()) {
            throw new ValidationException(errorMessage);
        }
        return value.trim();
    }

    private static String firstNonBlank(String primary, String fallback) {
        if (primary != null && !primary.isBlank()) {
            return primary.trim();
        }
        return fallback != null && !fallback.isBlank() ? fallback.trim() : null;
    }

    private static String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    private static boolean notEmpty(String value) {
        return value != null && !value.isEmpty();
    }
}
