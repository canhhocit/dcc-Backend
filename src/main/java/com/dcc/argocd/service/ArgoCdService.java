package com.dcc.argocd.service;

import com.dcc.argocd.client.ArgoCdClient;
import com.dcc.argocd.dto.ArgoCdApplicationDto;
import com.dcc.argocd.dto.ArgoCdConnectionDto;
import com.dcc.argocd.dto.ArgoCdSyncResultDto;
import com.dcc.argocd.dto.ArgoCdTestRequest;
import com.dcc.argocd.dto.ArgoCdTestResultDto;
import com.dcc.argocd.dto.ArgoCdUpsertRequest;
import com.dcc.argocd.entity.ArgoCdConnectionEntity;
import com.dcc.argocd.repository.ArgoCdConnectionRepository;
import com.dcc.audit.service.AuditService;
import com.dcc.common.exception.ResourceNotFoundException;
import com.dcc.common.exception.ValidationException;
import com.dcc.environment.security.SecretCryptoService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
public class ArgoCdService {

    private static final Pattern APP_NAME_PATTERN = Pattern.compile("^[a-zA-Z0-9._-]{1,128}$");

    private final ArgoCdConnectionRepository repository;
    private final SecretCryptoService cryptoService;
    private final ArgoCdClient argoCdClient;
    private final AuditService auditService;

    public ArgoCdService(
            ArgoCdConnectionRepository repository,
            SecretCryptoService cryptoService,
            ArgoCdClient argoCdClient,
            AuditService auditService
    ) {
        this.repository = repository;
        this.cryptoService = cryptoService;
        this.argoCdClient = argoCdClient;
        this.auditService = auditService;
    }

    @Transactional(readOnly = true)
    public List<ArgoCdConnectionDto> listConnections() {
        return repository.findAllByOrderByNameAsc().stream().map(this::toDto).toList();
    }

    @Transactional(readOnly = true)
    public ArgoCdTestResultDto testConnection(ArgoCdTestRequest req) {
        if (req == null) {
            throw new ValidationException("ArgoCD test request body is required");
        }
        ArgoCdConnectionEntity existing = null;
        if (req.connectionId() != null && !req.connectionId().isBlank()) {
            existing = repository.findById(req.connectionId().trim())
                    .orElseThrow(() -> new ResourceNotFoundException("ArgoCD connection not found: " + req.connectionId()));
        }
        String baseUrl = validateHttpUrl(firstNonBlank(req.baseUrl(), existing != null ? existing.getBaseUrl() : null));
        String token = (req.token() != null && !req.token().isBlank())
                ? req.token().trim()
                : (existing != null ? cryptoService.decrypt(existing.getEncryptedToken()) : null);
        if (token == null || token.isBlank()) {
            throw new ValidationException("ArgoCD API token is required");
        }
        boolean insecureTls = req.insecureTls() != null ? req.insecureTls() : (existing != null && existing.isInsecureTls());
        return argoCdClient.testConnection(baseUrl, token, insecureTls);
    }

    @Transactional
    public ArgoCdConnectionDto createConnection(ArgoCdUpsertRequest req) {
        if (req == null) {
            throw new ValidationException("ArgoCD connection request body is required");
        }
        String name = requireNonBlank(req.name(), "Connection name is required");
        if (repository.existsByNameIgnoreCase(name)) {
            throw new ValidationException("An ArgoCD connection named '" + name + "' already exists");
        }
        String baseUrl = validateHttpUrl(req.baseUrl());
        String token = requireNonBlank(req.token(), "ArgoCD API token is required");

        String now = Instant.now().toString();
        ArgoCdConnectionEntity entity = new ArgoCdConnectionEntity();
        entity.setId(UUID.randomUUID().toString());
        entity.setName(name);
        entity.setBaseUrl(baseUrl);
        entity.setEncryptedToken(cryptoService.encrypt(token));
        entity.setInsecureTls(Boolean.TRUE.equals(req.insecureTls()));
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);

        ArgoCdConnectionEntity saved = repository.save(entity);
        auditService.record("ARGOCD_CREATE", "ARGOCD", saved.getId(), "SUCCESS",
                "Added ArgoCD connection '" + saved.getName() + "' (" + saved.getBaseUrl() + ")");
        return toDto(saved);
    }

    @Transactional
    public Map<String, Object> deleteConnection(String id) {
        ArgoCdConnectionEntity entity = requireConnection(id);
        repository.delete(entity);
        auditService.record("ARGOCD_DELETE", "ARGOCD", entity.getId(), "SUCCESS",
                "Deleted ArgoCD connection '" + entity.getName() + "'");
        return Map.of("id", entity.getId(), "deleted", true, "message", "Deleted ArgoCD connection '" + entity.getName() + "'");
    }

    @Transactional(readOnly = true)
    public List<ArgoCdApplicationDto> listApplications(String connectionId) {
        ArgoCdConnectionEntity conn = requireConnection(connectionId);
        return argoCdClient.listApplications(
                conn.getBaseUrl(),
                cryptoService.decrypt(conn.getEncryptedToken()),
                conn.isInsecureTls()
        );
    }

    @Transactional
    public ArgoCdSyncResultDto syncApplication(String connectionId, String appName) {
        String validApp = validateAppName(appName);
        ArgoCdConnectionEntity conn = requireConnection(connectionId);
        try {
            ArgoCdSyncResultDto res = argoCdClient.syncApplication(
                    conn.getId(),
                    conn.getBaseUrl(),
                    cryptoService.decrypt(conn.getEncryptedToken()),
                    conn.isInsecureTls(),
                    validApp
            );
            auditService.record("ARGOCD_APP_SYNC", "ARGOCD_APP", validApp, "SUCCESS",
                    "Synced ArgoCD application '" + validApp + "' on " + conn.getName());
            return res;
        } catch (RuntimeException ex) {
            auditService.record("ARGOCD_APP_SYNC", "ARGOCD_APP", validApp, "FAILED", ex.getMessage());
            throw ex;
        }
    }

    private ArgoCdConnectionEntity requireConnection(String id) {
        if (id == null || id.isBlank()) {
            throw new ValidationException("ArgoCD connection ID is required");
        }
        return repository.findById(id.trim())
                .orElseThrow(() -> new ResourceNotFoundException("ArgoCD connection not found: " + id));
    }

    private ArgoCdConnectionDto toDto(ArgoCdConnectionEntity e) {
        return new ArgoCdConnectionDto(
                e.getId(), e.getName(), e.getBaseUrl(), e.isInsecureTls(),
                e.getEncryptedToken() != null && !e.getEncryptedToken().isBlank(),
                e.getCreatedAt(), e.getUpdatedAt()
        );
    }

    private static String validateAppName(String raw) {
        String name = requireNonBlank(raw, "ArgoCD application name is required");
        if (!APP_NAME_PATTERN.matcher(name).matches()) {
            throw new ValidationException("Invalid ArgoCD application name: " + name);
        }
        return name;
    }

    private static String validateHttpUrl(String raw) {
        String val = requireNonBlank(raw, "ArgoCD URL is required");
        try {
            URI uri = URI.create(val);
            String scheme = uri.getScheme();
            if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) || uri.getHost() == null) {
                throw new ValidationException("ArgoCD URL must be a valid http:// or https:// URL");
            }
            return val;
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("ArgoCD URL must be a valid http:// or https:// URL");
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
}
