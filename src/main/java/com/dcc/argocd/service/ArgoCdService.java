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
import com.dcc.auth.security.AuthContext;
import com.dcc.common.exception.DccException;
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
import java.util.function.Function;
import java.util.regex.Pattern;

@Service
public class ArgoCdService {

    private static final String AUTH_TOKEN = "TOKEN";
    private static final String AUTH_PASSWORD = "PASSWORD";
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
        String userId = AuthContext.currentUserId();
        List<ArgoCdConnectionEntity> list = userId != null
                ? repository.findAllByUserIdOrderByNameAsc(userId)
                : repository.findAllByOrderByNameAsc();
        return list.stream().map(this::toDto).toList();
    }

    @Transactional(readOnly = true)
    public ArgoCdTestResultDto testConnection(ArgoCdTestRequest req) {
        if (req == null) {
            throw new ValidationException("ArgoCD test request body is required");
        }
        ArgoCdConnectionEntity existing = null;
        if (req.connectionId() != null && !req.connectionId().isBlank()) {
            existing = requireConnection(req.connectionId());
        }
        String baseUrl = validateHttpUrl(firstNonBlank(req.baseUrl(), existing != null ? existing.getBaseUrl() : null));
        String authType = resolveAuthType(req.authType(), existing != null ? existing.getAuthType() : AUTH_TOKEN);
        boolean insecureTls = req.insecureTls() != null ? req.insecureTls() : (existing != null && existing.isInsecureTls());

        if (AUTH_PASSWORD.equals(authType)) {
            String username = requireNonBlank(
                    firstNonBlank(req.username(), existing != null ? existing.getUsername() : null),
                    "ArgoCD username is required"
            );
            String password = (req.password() != null && !req.password().isBlank())
                    ? req.password()
                    : (existing != null && existing.getEncryptedPassword() != null
                        ? cryptoService.decrypt(existing.getEncryptedPassword())
                        : null);
            if (password == null || password.isBlank()) {
                throw new ValidationException("ArgoCD password is required");
            }
            try {
                String sessionToken = argoCdClient.createSession(baseUrl, username, password, insecureTls);
                return argoCdClient.testConnection(baseUrl, sessionToken, insecureTls);
            } catch (DccException ex) {
                return new ArgoCdTestResultDto(false, null, 0L, ex.getMessage());
            }
        }

        String token = (req.token() != null && !req.token().isBlank())
                ? req.token().trim()
                : (existing != null ? cryptoService.decrypt(existing.getEncryptedToken()) : null);
        if (token == null || token.isBlank()) {
            throw new ValidationException("ArgoCD API token is required");
        }
        return argoCdClient.testConnection(baseUrl, token, insecureTls);
    }

    @Transactional
    public ArgoCdConnectionDto createConnection(ArgoCdUpsertRequest req) {
        if (req == null) {
            throw new ValidationException("ArgoCD connection request body is required");
        }
        String userId = AuthContext.currentUserId();
        String name = requireNonBlank(req.name(), "Connection name is required");
        boolean exists = userId != null
                ? repository.existsByUserIdAndNameIgnoreCase(userId, name)
                : repository.existsByNameIgnoreCase(name);
        if (exists) {
            throw new ValidationException("An ArgoCD connection named '" + name + "' already exists");
        }
        String baseUrl = validateHttpUrl(req.baseUrl());
        String authType = resolveAuthType(req.authType(), AUTH_TOKEN);
        boolean insecureTls = Boolean.TRUE.equals(req.insecureTls());

        String now = Instant.now().toString();
        ArgoCdConnectionEntity entity = new ArgoCdConnectionEntity();
        entity.setId(UUID.randomUUID().toString());
        entity.setUserId(userId);
        entity.setName(name);
        entity.setBaseUrl(baseUrl);
        entity.setAuthType(authType);
        entity.setInsecureTls(insecureTls);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);

        if (AUTH_PASSWORD.equals(authType)) {
            String username = requireNonBlank(req.username(), "ArgoCD username is required");
            String password = requireNonBlank(req.password(), "ArgoCD password is required");
            String sessionToken = argoCdClient.createSession(baseUrl, username, password, insecureTls);
            entity.setUsername(username);
            entity.setEncryptedPassword(cryptoService.encrypt(password));
            entity.setEncryptedToken(cryptoService.encrypt(sessionToken != null ? sessionToken : ""));
        } else {
            String token = requireNonBlank(req.token(), "ArgoCD API token is required");
            entity.setEncryptedToken(cryptoService.encrypt(token));
        }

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

    @Transactional
    public List<ArgoCdApplicationDto> listApplications(String connectionId) {
        ArgoCdConnectionEntity conn = requireConnection(connectionId);
        return executeWithAuth(conn, token -> argoCdClient.listApplications(
                conn.getBaseUrl(),
                token,
                conn.isInsecureTls()
        ));
    }

    @Transactional
    public ArgoCdSyncResultDto syncApplication(String connectionId, String appName) {
        String validApp = validateAppName(appName);
        ArgoCdConnectionEntity conn = requireConnection(connectionId);
        try {
            ArgoCdSyncResultDto res = executeWithAuth(conn, token -> argoCdClient.syncApplication(
                    conn.getId(),
                    conn.getBaseUrl(),
                    token,
                    conn.isInsecureTls(),
                    validApp
            ));
            auditService.record("ARGOCD_APP_SYNC", "ARGOCD_APP", validApp, "SUCCESS",
                    "Synced ArgoCD application '" + validApp + "' on " + conn.getName());
            return res;
        } catch (RuntimeException ex) {
            auditService.record("ARGOCD_APP_SYNC", "ARGOCD_APP", validApp, "FAILED", ex.getMessage());
            throw ex;
        }
    }

    private <T> T executeWithAuth(ArgoCdConnectionEntity conn, Function<String, T> action) {
        String token = conn.getEncryptedToken() != null && !conn.getEncryptedToken().isBlank()
                ? cryptoService.decrypt(conn.getEncryptedToken())
                : "";
        boolean isPasswordMode = AUTH_PASSWORD.equalsIgnoreCase(conn.getAuthType());
        if (token.isBlank() && isPasswordMode) {
            token = refreshSessionToken(conn);
        }
        try {
            return action.apply(token);
        } catch (DccException ex) {
            if (isPasswordMode && "ARGOCD_AUTH_ERROR".equals(ex.getCode())) {
                String refreshed = refreshSessionToken(conn);
                return action.apply(refreshed);
            }
            throw ex;
        }
    }

    private String refreshSessionToken(ArgoCdConnectionEntity conn) {
        String username = requireNonBlank(conn.getUsername(), "ArgoCD username is missing");
        String password = conn.getEncryptedPassword() != null && !conn.getEncryptedPassword().isBlank()
                ? cryptoService.decrypt(conn.getEncryptedPassword())
                : "";
        if (password.isBlank()) {
            throw new ValidationException("ArgoCD password is missing");
        }
        String newToken = argoCdClient.createSession(conn.getBaseUrl(), username, password, conn.isInsecureTls());
        conn.setEncryptedToken(cryptoService.encrypt(newToken));
        conn.setUpdatedAt(Instant.now().toString());
        repository.save(conn);
        return newToken;
    }

    private ArgoCdConnectionEntity requireConnection(String id) {
        if (id == null || id.isBlank()) {
            throw new ValidationException("ArgoCD connection ID is required");
        }
        ArgoCdConnectionEntity entity = repository.findById(id.trim())
                .orElseThrow(() -> new ResourceNotFoundException("ArgoCD connection not found: " + id));
        String userId = AuthContext.currentUserId();
        if (userId != null && !userId.equals(entity.getUserId())) {
            throw new ResourceNotFoundException("ArgoCD connection not found: " + id);
        }
        return entity;
    }

    private ArgoCdConnectionDto toDto(ArgoCdConnectionEntity e) {
        String authType = e.getAuthType() != null && !e.getAuthType().isBlank() ? e.getAuthType() : AUTH_TOKEN;
        return new ArgoCdConnectionDto(
                e.getId(), e.getName(), e.getBaseUrl(), authType, e.getUsername(), e.isInsecureTls(),
                e.getEncryptedToken() != null && !e.getEncryptedToken().isBlank(),
                e.getEncryptedPassword() != null && !e.getEncryptedPassword().isBlank(),
                e.getCreatedAt(), e.getUpdatedAt()
        );
    }

    private static String resolveAuthType(String raw, String fallback) {
        String val = (raw != null && !raw.isBlank()) ? raw.trim().toUpperCase() : fallback;
        if (AUTH_TOKEN.equals(val) || AUTH_PASSWORD.equals(val)) {
            return val;
        }
        throw new ValidationException("Unsupported ArgoCD auth type: " + val + " (expected TOKEN or PASSWORD)");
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
