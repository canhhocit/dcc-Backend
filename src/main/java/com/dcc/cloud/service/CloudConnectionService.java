package com.dcc.cloud.service;

import com.dcc.audit.service.AuditService;
import com.dcc.auth.security.AuthContext;
import com.dcc.cloud.client.CloudProviderClient;
import com.dcc.cloud.dto.CloudActionResultDto;
import com.dcc.cloud.dto.CloudConnectionDto;
import com.dcc.cloud.dto.CloudConnectionTestRequest;
import com.dcc.cloud.dto.CloudConnectionTestResultDto;
import com.dcc.cloud.dto.CloudConnectionUpsertRequest;
import com.dcc.cloud.dto.CloudResourceDto;
import com.dcc.cloud.entity.CloudConnectionEntity;
import com.dcc.cloud.repository.CloudConnectionRepository;
import com.dcc.common.exception.ResourceNotFoundException;
import com.dcc.common.exception.ValidationException;
import com.dcc.environment.security.SecretCryptoService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.net.InetAddress;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Service
public class CloudConnectionService {

    private static final long CONNECTION_TIMEOUT_SECONDS = 20;
    private static final Map<String, String> DEFAULT_BASE_URLS = Map.of(
            "VERCEL", "https://api.vercel.com",
            "RENDER", "https://api.render.com",
            "NEON", "https://console.neon.tech",
            "SUPABASE", "https://api.supabase.com"
    );
    private static final Map<String, String> DEFAULT_LAYERS = Map.of(
            "VERCEL", "FE",
            "RENDER", "BE",
            "NEON", "DB",
            "SUPABASE", "DB"
    );

    private final CloudConnectionRepository repository;
    private final SecretCryptoService cryptoService;
    private final CloudProviderClient providerClient;
    private final AuditService auditService;
    private final ExecutorService connectionExecutor;

    @Autowired
    public CloudConnectionService(
            CloudConnectionRepository repository,
            SecretCryptoService cryptoService,
            CloudProviderClient providerClient,
            AuditService auditService,
            @Qualifier("cloudConnectionExecutor") ExecutorService connectionExecutor
    ) {
        this.repository = repository;
        this.cryptoService = cryptoService;
        this.providerClient = providerClient;
        this.auditService = auditService;
        this.connectionExecutor = connectionExecutor;
    }

    public CloudConnectionService(
            CloudConnectionRepository repository,
            SecretCryptoService cryptoService,
            CloudProviderClient providerClient,
            AuditService auditService
    ) {
        this(repository, cryptoService, providerClient, auditService, ForkJoinPool.commonPool());
    }

    @Transactional(readOnly = true)
    public List<CloudConnectionDto> listConnections(String layer, String provider) {
        return filterConnections(layer, provider).stream().map(this::toDto).toList();
    }

    @Transactional
    public CloudConnectionDto createConnection(CloudConnectionUpsertRequest request) {
        if (request == null) throw new ValidationException("Cloud connection body is required");
        String userId = AuthContext.currentUserId();
        String name = required(request.name(), "Connection name is required");
        boolean exists = userId != null
                ? repository.existsByUserIdAndNameIgnoreCase(userId, name)
                : repository.existsByNameIgnoreCase(name);
        if (exists) {
            throw new ValidationException("A cloud connection named '" + name + "' already exists");
        }
        String provider = normalizeProvider(request.provider());
        String layer = normalizeLayer(request.layer(), provider);
        String baseUrl = validateProviderUrl(firstNonBlank(request.baseUrl(), DEFAULT_BASE_URLS.get(provider)), provider);
        String token = required(request.apiToken(), "API token is required");
        String healthUrl = validateHealthUrl(request.healthCheckUrl());

        String now = Instant.now().toString();
        CloudConnectionEntity entity = new CloudConnectionEntity();
        entity.setId(UUID.randomUUID().toString());
        entity.setUserId(userId);
        entity.setName(name);
        entity.setProvider(provider);
        entity.setLayer(layer);
        entity.setBaseUrl(baseUrl);
        entity.setProjectRef(blankToNull(request.projectRef()));
        entity.setApiTokenEncrypted(cryptoService.encrypt(token));
        entity.setHealthCheckUrl(healthUrl);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        CloudConnectionEntity saved = repository.save(entity);
        auditService.record("CLOUD_CONNECTION_CREATE", "CLOUD_CONNECTION", saved.getId(), "SUCCESS",
                "Added " + provider + " cloud connection '" + name + "'");
        return toDto(saved);
    }

    @Transactional
    public CloudConnectionDto updateConnection(String id, CloudConnectionUpsertRequest request) {
        if (request == null) throw new ValidationException("Cloud connection body is required");
        CloudConnectionEntity entity = requireConnection(id);
        String userId = AuthContext.currentUserId();
        String name = required(request.name(), "Connection name is required");
        boolean exists = userId != null
                ? repository.existsByUserIdAndNameIgnoreCaseAndIdNot(userId, name, entity.getId())
                : repository.existsByNameIgnoreCaseAndIdNot(name, entity.getId());
        if (exists) {
            throw new ValidationException("A cloud connection named '" + name + "' already exists");
        }
        String provider = normalizeProvider(request.provider());
        String layer = normalizeLayer(request.layer(), provider);
        String baseUrl = validateProviderUrl(firstNonBlank(request.baseUrl(), DEFAULT_BASE_URLS.get(provider)), provider);
        String healthUrl = validateHealthUrl(request.healthCheckUrl());

        entity.setName(name);
        entity.setProvider(provider);
        entity.setLayer(layer);
        entity.setBaseUrl(baseUrl);
        entity.setProjectRef(blankToNull(request.projectRef()));
        entity.setHealthCheckUrl(healthUrl);
        if (request.apiToken() != null && !request.apiToken().isBlank()) {
            entity.setApiTokenEncrypted(cryptoService.encrypt(request.apiToken().trim()));
        }
        entity.setUpdatedAt(Instant.now().toString());
        CloudConnectionEntity saved = repository.save(entity);
        auditService.record("CLOUD_CONNECTION_UPDATE", "CLOUD_CONNECTION", saved.getId(), "SUCCESS",
                "Updated cloud connection '" + saved.getName() + "'");
        return toDto(saved);
    }

    @Transactional
    public Map<String, Object> deleteConnection(String id) {
        CloudConnectionEntity entity = requireConnection(id);
        repository.delete(entity);
        auditService.record("CLOUD_CONNECTION_DELETE", "CLOUD_CONNECTION", entity.getId(), "SUCCESS",
                "Deleted cloud connection '" + entity.getName() + "'");
        return Map.of("id", entity.getId(), "deleted", true);
    }

    public CloudConnectionTestResultDto testConnection(CloudConnectionTestRequest request) {
        if (request == null) throw new ValidationException("Cloud connection test body is required");
        CloudConnectionEntity existing = request.connectionId() == null || request.connectionId().isBlank()
                ? null : requireConnection(request.connectionId());
        String provider = normalizeProvider(firstNonBlank(request.provider(), existing == null ? null : existing.getProvider()));
        String baseUrl = validateProviderUrl(firstNonBlank(request.baseUrl(), existing == null ? null : existing.getBaseUrl()), provider);
        String projectRef = firstNonBlank(request.projectRef(), existing == null ? null : existing.getProjectRef());
        String token = firstNonBlank(request.apiToken(), existing == null ? null
                : cryptoService.decrypt(existing.getApiTokenEncrypted()));
        if (token == null) throw new ValidationException("API token is required");
        return providerClient.test(provider, baseUrl, projectRef, token);
    }

    public List<CloudResourceDto> listResources(String layer, String provider) {
        List<CloudConnectionEntity> connections = filterConnections(layer, provider);
        List<CompletableFuture<List<CloudResourceDto>>> tasks = new ArrayList<>(connections.size());
        for (CloudConnectionEntity connection : connections) {
            try {
                tasks.add(CompletableFuture.supplyAsync(
                                () -> providerClient.listResources(
                                        connection,
                                        cryptoService.decrypt(connection.getApiTokenEncrypted())
                                ),
                                connectionExecutor
                        )
                        .orTimeout(CONNECTION_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                        .exceptionally(error -> List.of(unavailableConnection(connection, unwrap(error)))));
            } catch (RejectedExecutionException ex) {
                tasks.add(CompletableFuture.completedFuture(List.of(unavailableConnection(connection, ex))));
            }
        }
        CompletableFuture.allOf(tasks.toArray(CompletableFuture[]::new)).join();
        return tasks.stream().flatMap(task -> task.join().stream()).toList();
    }

    public CloudActionResultDto redeploy(String connectionId, String resourceId) {
        CloudConnectionEntity connection = requireConnection(connectionId);
        if (!"VERCEL".equals(connection.getProvider()) && !"RENDER".equals(connection.getProvider())) {
            throw new ValidationException("Redeploy is supported only for Vercel and Render");
        }
        String message = providerClient.redeploy(connection, required(resourceId, "Resource ID is required"),
                cryptoService.decrypt(connection.getApiTokenEncrypted()));
        auditService.record("CLOUD_REDEPLOY", "CLOUD_RESOURCE", resourceId, "SUCCESS",
                "Triggered redeploy for '" + resourceId + "' on " + connection.getName());
        return new CloudActionResultDto(connectionId, resourceId, true, message);
    }

    public CloudConnectionTestResultDto healthCheck(String connectionId) {
        CloudConnectionEntity connection = requireConnection(connectionId);
        if (connection.getHealthCheckUrl() == null || connection.getHealthCheckUrl().isBlank()) {
            throw new ValidationException("No health check URL is configured for this connection");
        }
        return providerClient.checkHealth(connection.getHealthCheckUrl());
    }

    private List<CloudConnectionEntity> filterConnections(String layer, String provider) {
        String userId = AuthContext.currentUserId();
        String normalizedLayer = normalizeOptional(layer, "layer");
        String normalizedProvider = normalizeOptional(provider, "provider");
        if (userId != null) {
            if (normalizedLayer != null && normalizedProvider != null) {
                return repository.findAllByUserIdAndLayerAndProviderOrderByNameAsc(userId, normalizedLayer, normalizedProvider);
            }
            if (normalizedLayer != null) return repository.findAllByUserIdAndLayerOrderByNameAsc(userId, normalizedLayer);
            if (normalizedProvider != null) return repository.findAllByUserIdAndProviderOrderByNameAsc(userId, normalizedProvider);
            return repository.findAllByUserIdOrderByNameAsc(userId);
        }
        if (normalizedLayer != null && normalizedProvider != null) {
            return repository.findAllByLayerAndProviderOrderByNameAsc(normalizedLayer, normalizedProvider);
        }
        if (normalizedLayer != null) return repository.findAllByLayerOrderByNameAsc(normalizedLayer);
        if (normalizedProvider != null) return repository.findAllByProviderOrderByNameAsc(normalizedProvider);
        return repository.findAllByOrderByNameAsc();
    }

    private CloudConnectionEntity requireConnection(String id) {
        if (id == null || id.isBlank()) throw new ValidationException("Cloud connection ID is required");
        CloudConnectionEntity entity = repository.findById(id.trim())
                .orElseThrow(() -> new ResourceNotFoundException("Cloud connection not found: " + id));
        String userId = AuthContext.currentUserId();
        if (userId != null && !userId.equals(entity.getUserId())) {
            throw new ResourceNotFoundException("Cloud connection not found: " + id);
        }
        return entity;
    }

    private CloudConnectionDto toDto(CloudConnectionEntity entity) {
        return new CloudConnectionDto(entity.getId(), entity.getName(), entity.getProvider(), entity.getLayer(),
                entity.getBaseUrl(), entity.getProjectRef(), entity.getHealthCheckUrl(),
                entity.getApiTokenEncrypted() != null && !entity.getApiTokenEncrypted().isBlank(),
                entity.getCreatedAt(), entity.getUpdatedAt());
    }

    private static String normalizeProvider(String raw) {
        String provider = required(raw, "Provider is required").toUpperCase(Locale.ROOT);
        if (!DEFAULT_BASE_URLS.containsKey(provider)) {
            throw new ValidationException("Provider must be VERCEL, RENDER, NEON, or SUPABASE");
        }
        return provider;
    }

    private static String normalizeLayer(String raw, String provider) {
        if (raw == null || raw.isBlank()) return DEFAULT_LAYERS.get(provider);
        String layer = raw.trim().toUpperCase(Locale.ROOT);
        if (!List.of("FE", "BE", "DB").contains(layer)) {
            throw new ValidationException("Layer must be FE, BE, or DB");
        }
        return layer;
    }

    private static String normalizeOptional(String raw, String field) {
        if (raw == null || raw.isBlank()) return null;
        String value = raw.trim().toUpperCase(Locale.ROOT);
        if ("layer".equals(field) && !List.of("FE", "BE", "DB").contains(value)) {
            throw new ValidationException("Layer must be FE, BE, or DB");
        }
        if ("provider".equals(field) && !DEFAULT_BASE_URLS.containsKey(value)) {
            throw new ValidationException("Provider must be VERCEL, RENDER, NEON, or SUPABASE");
        }
        return value;
    }

    private static String validateProviderUrl(String raw, String provider) {
        String value = required(raw, "API base URL is required").replaceAll("/+$", "");
        try {
            URI uri = URI.create(value);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                    || (uri.getPort() != -1 && uri.getPort() != 443)) {
                throw new IllegalArgumentException();
            }
            String host = uri.getHost().toLowerCase(Locale.ROOT);
            if (host.equals("localhost") || host.endsWith(".localhost")
                    || host.endsWith(".local") || host.endsWith(".internal")
                    || isPrivateIpLiteral(host)) {
                throw new IllegalArgumentException();
            }
            return value;
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("API base URL must be a public HTTPS URL for " + provider);
        }
    }

    private static boolean isPrivateIpLiteral(String host) {
        if (!host.matches("[0-9.]+") && !host.contains(":")) return false;
        try {
            InetAddress address = InetAddress.getByName(host);
            return address.isAnyLocalAddress() || address.isLoopbackAddress()
                    || address.isLinkLocalAddress() || address.isSiteLocalAddress()
                    || address.isMulticastAddress();
        } catch (Exception ex) {
            return true;
        }
    }

    private static String validateHealthUrl(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            URI uri = URI.create(raw.trim());
            String host = uri.getHost();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null
                    || uri.getUserInfo() != null || uri.getFragment() != null
                    || host.equalsIgnoreCase("localhost") || host.endsWith(".local")
                    || host.equals("127.0.0.1") || host.equals("::1")) {
                throw new IllegalArgumentException();
            }
            return uri.toString();
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("Health check URL must be a public HTTPS URL");
        }
    }

    private static String required(String value, String message) {
        if (value == null || value.isBlank()) throw new ValidationException(message);
        return value.trim();
    }

    private static String firstNonBlank(String first, String fallback) {
        if (first != null && !first.isBlank()) return first.trim();
        return fallback == null || fallback.isBlank() ? null : fallback.trim();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String safeMessage(Throwable ex) {
        if (ex instanceof TimeoutException) return "Cloud provider request timed out";
        String message = ex.getMessage();
        return message == null || message.isBlank() ? "Provider request failed" : message;
    }

    private static CloudResourceDto unavailableConnection(CloudConnectionEntity connection, Throwable error) {
        return new CloudResourceDto(
                connection.getId() + "-unavailable", connection.getId(), connection.getName(),
                connection.getProvider(), connection.getLayer(), connection.getName(),
                "OFFLINE", null, null, null, null, null,
                "Unable to load resources: " + safeMessage(error), false
        );
    }

    private static Throwable unwrap(Throwable error) {
        Throwable cause = error;
        while ((cause instanceof CompletionException || cause instanceof java.util.concurrent.ExecutionException)
                && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }
}
