package com.dcc.environment.service;

import com.dcc.audit.service.AuditService;
import com.dcc.common.exception.ResourceNotFoundException;
import com.dcc.common.exception.SshOperationException;
import com.dcc.common.exception.ValidationException;
import com.dcc.environment.dto.EnvironmentDeleteResultDto;
import com.dcc.environment.dto.EnvironmentDto;
import com.dcc.environment.dto.EnvironmentTestRequest;
import com.dcc.environment.dto.EnvironmentTestResultDto;
import com.dcc.environment.dto.EnvironmentUpsertRequest;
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
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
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

    @Transactional(readOnly = true)
    public List<EnvironmentDto> listEnvironments() {
        List<EnvironmentDto> result = new ArrayList<>();
        result.add(EnvironmentDto.local());
        for (RemoteEnvironmentEntity entity : repository.findAllByOrderByNameAsc()) {
            result.add(toDto(entity));
        }
        return result;
    }

    @Transactional(readOnly = true)
    public ResolvedRemoteEnvironment resolveRemoteEnvironment(String envId) {
        if (isLocal(envId)) {
            throw new ValidationException("Expected a remote environment ID, got 'local'");
        }
        String trimmedId = envId.trim();
        RemoteEnvironmentEntity entity = repository.findById(trimmedId)
                .orElseThrow(() -> new ResourceNotFoundException("Remote environment not found: " + trimmedId));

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
            existing = repository.findById(envId)
                    .orElseThrow(() -> new ResourceNotFoundException("Remote environment not found: " + envId));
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

        String name = validateName(request.name());
        if (LOCAL_ENV_ID.equalsIgnoreCase(name)) {
            throw new ValidationException("Environment name 'local' is reserved");
        }
        if (repository.existsByNameIgnoreCase(name)) {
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
        RemoteEnvironmentEntity entity = repository.findById(trimmedId)
                .orElseThrow(() -> new ResourceNotFoundException("Remote environment not found: " + trimmedId));

        String name = validateName(request.name());
        if (LOCAL_ENV_ID.equalsIgnoreCase(name)) {
            throw new ValidationException("Environment name 'local' is reserved");
        }
        if (repository.existsByNameIgnoreCaseAndIdNot(name, trimmedId)) {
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
        RemoteEnvironmentEntity entity = repository.findById(trimmedId)
                .orElseThrow(() -> new ResourceNotFoundException("Remote environment not found: " + trimmedId));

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
                entity.getEncryptedSecret() != null && !entity.getEncryptedSecret().isBlank(),
                entity.getEncryptedPassphrase() != null && !entity.getEncryptedPassphrase().isBlank(),
                false,
                entity.getCreatedAt(),
                entity.getUpdatedAt()
        );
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
