package com.dcc.cloud.client;

import com.dcc.cloud.dto.CloudConnectionTestResultDto;
import com.dcc.cloud.dto.CloudResourceDto;
import com.dcc.cloud.entity.CloudConnectionEntity;
import com.dcc.common.exception.DccException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.Callable;
import java.util.function.Function;

@Component
public class HttpCloudProviderClient implements CloudProviderClient {

    private static final long RESOURCE_TIMEOUT_SECONDS = 15;
    private final CloudHttpTransport transport;
    private final ObjectMapper objectMapper;
    private final ExecutorService resourceExecutor;

    @Autowired
    public HttpCloudProviderClient(
            CloudHttpTransport transport,
            ObjectMapper objectMapper,
            @Qualifier("cloudResourceExecutor") ExecutorService resourceExecutor
    ) {
        this.transport = transport;
        this.objectMapper = objectMapper;
        this.resourceExecutor = resourceExecutor;
    }

    public HttpCloudProviderClient(CloudHttpTransport transport, ObjectMapper objectMapper) {
        this(transport, objectMapper, ForkJoinPool.commonPool());
    }

    @Override
    public CloudConnectionTestResultDto test(String provider, String baseUrl, String projectRef, String token) {
        long start = System.nanoTime();
        try {
            CloudHttpTransport.HttpResult response = switch (provider) {
                case "VERCEL" -> transport.get(baseUrl + "/v9/projects?limit=1" + teamQuery(projectRef), token);
                case "RENDER" -> transport.get(baseUrl + "/v1/services?limit=1", token);
                case "NEON" -> transport.get(baseUrl + "/api/v2/projects", token);
                case "SUPABASE" -> isSupabaseManagement(baseUrl)
                        ? transport.get(baseUrl + "/v1/projects", token)
                        : transport.getWithApiKey(baseUrl + "/rest/v1/", token);
                default -> throw new IllegalArgumentException("Unsupported cloud provider");
            };
            boolean ok = isSuccessful(response.statusCode());
            return new CloudConnectionTestResultDto(ok, elapsedMs(start),
                    ok ? "Connection successful" : "Provider returned HTTP " + response.statusCode());
        } catch (RuntimeException ex) {
            return new CloudConnectionTestResultDto(false, elapsedMs(start), safeMessage(ex));
        }
    }

    @Override
    public List<CloudResourceDto> listResources(CloudConnectionEntity connection, String token) {
        return switch (connection.getProvider()) {
            case "VERCEL" -> listVercel(connection, token);
            case "RENDER" -> listRender(connection, token);
            case "NEON" -> listNeon(connection, token);
            case "SUPABASE" -> listSupabase(connection, token);
            default -> throw providerError("Unsupported cloud provider");
        };
    }

    @Override
    public String redeploy(CloudConnectionEntity connection, String resourceId, String token) {
        if ("RENDER".equals(connection.getProvider())) {
            CloudHttpTransport.HttpResult response = transport.postJson(
                    connection.getBaseUrl() + "/v1/services/" + pathSegment(resourceId) + "/deploys",
                    token,
                    "{\"clearCache\":\"do_not_clear\"}"
            );
            requireSuccessful(response, "Render rejected the deploy request");
            return "Render deploy triggered";
        }
        if ("VERCEL".equals(connection.getProvider())) {
            JsonNode deployments = getJson(connection.getBaseUrl() + "/v6/deployments?limit=1&projectId="
                    + queryValue(resourceId) + teamQuery(connection.getProjectRef()), token);
            JsonNode first = arrayOrField(deployments, "deployments").path(0);
            String deploymentId = text(first, "uid", text(first, "id", null));
            if (deploymentId == null) {
                throw providerError("No deployment is available to redeploy");
            }
            CloudHttpTransport.HttpResult response = transport.postJson(
                    connection.getBaseUrl() + "/v13/deployments/" + pathSegment(deploymentId)
                            + "/redeploy" + firstTeamQuery(connection.getProjectRef()),
                    token,
                    "{}"
            );
            requireSuccessful(response, "Vercel rejected the redeploy request");
            return "Vercel redeploy triggered";
        }
        throw providerError("Redeploy is supported only for Vercel and Render");
    }

    @Override
    public CloudConnectionTestResultDto checkHealth(String healthCheckUrl) {
        long start = System.nanoTime();
        try {
            CloudHttpTransport.HttpResult response = transport.get(healthCheckUrl, "");
            boolean ok = isSuccessful(response.statusCode());
            return new CloudConnectionTestResultDto(ok, elapsedMs(start),
                    ok ? "Health check passed (HTTP " + response.statusCode() + ")"
                            : "Health check returned HTTP " + response.statusCode());
        } catch (RuntimeException ex) {
            return new CloudConnectionTestResultDto(false, elapsedMs(start), safeMessage(ex));
        }
    }

    private List<CloudResourceDto> listVercel(CloudConnectionEntity connection, String token) {
        JsonNode projectResponse = getJson(connection.getBaseUrl() + "/v9/projects?limit=100"
                + teamQuery(connection.getProjectRef()), token);
        JsonNode projects = arrayOrField(projectResponse, "projects");
        List<CompletableFuture<CloudResourceDto>> tasks = new ArrayList<>();
        for (JsonNode project : projects) {
            String id = text(project, "id", text(project, "projectId", null));
            String name = text(project, "name", "Vercel project");
            if (id == null) {
                tasks.add(CompletableFuture.completedFuture(resource(
                        connection, name, name, "UNKNOWN", null, null, null, null, null, null, false
                )));
                continue;
            }
            tasks.add(resourceTask(
                    () -> vercelProjectResource(connection, token, id, name),
                    error -> resource(connection, id, name, "OFFLINE", null, null, null,
                            null, null, "Unable to load deployments: " + safeMessage(error), false)
            ));
        }
        return awaitResources(tasks);
    }

    private List<CloudResourceDto> listRender(CloudConnectionEntity connection, String token) {
        JsonNode servicesResponse = getJson(connection.getBaseUrl() + "/v1/services?limit=100", token);
        JsonNode services = asArray(servicesResponse);
        List<CompletableFuture<CloudResourceDto>> tasks = new ArrayList<>();
        for (JsonNode entry : services) {
            JsonNode service = entry.has("service") ? entry.path("service") : entry;
            String id = text(service, "id", null);
            String name = text(service, "name", "Render service");
            if (id == null) {
                tasks.add(CompletableFuture.completedFuture(renderServiceResource(connection, service, null, name)));
                continue;
            }
            tasks.add(resourceTask(
                    () -> {
                        JsonNode deploys = asArray(getJson(connection.getBaseUrl() + "/v1/services/"
                                + pathSegment(id) + "/deploys?limit=5", token));
                        JsonNode latest = deploys.isEmpty() ? null
                                : deploys.path(0).has("deploy") ? deploys.path(0).path("deploy") : deploys.path(0);
                        return renderServiceResource(connection, service, latest, name);
                    },
                    error -> resource(connection, id, name, "OFFLINE", null, null, null,
                            null, null, "Unable to load deployments: " + safeMessage(error), false)
            ));
        }
        return awaitResources(tasks);
    }

    private List<CloudResourceDto> listNeon(CloudConnectionEntity connection, String token) {
        JsonNode response = getJson(connection.getBaseUrl() + "/api/v2/projects", token);
        JsonNode projects = arrayOrField(response, "projects");
        List<CompletableFuture<CloudResourceDto>> tasks = new ArrayList<>();
        for (JsonNode project : projects) {
            String id = text(project, "id", text(project, "project_id", null));
            String name = text(project, "name", "Neon project");
            if (id == null) {
                tasks.add(CompletableFuture.completedFuture(resource(
                        connection, name, name, "UNKNOWN", null, null, null,
                        text(project.path("region_id"), "", null), text(project, "updated_at", null), null, false
                )));
                continue;
            }
            tasks.add(resourceTask(
                    () -> neonProjectResource(connection, token, project, id, name),
                    error -> resource(connection, id, name, "OFFLINE", null, null,
                            null, text(project.path("region_id"), "", null), null,
                            "Unable to load project details: " + safeMessage(error), false)
            ));
        }
        return awaitResources(tasks);
    }

    private List<CloudResourceDto> listSupabase(CloudConnectionEntity connection, String token) {
        if (!isSupabaseManagement(connection.getBaseUrl())) {
            CloudConnectionTestResultDto health = test("SUPABASE", connection.getBaseUrl(),
                    connection.getProjectRef(), token);
            String ref = connection.getProjectRef();
            String url = connection.getBaseUrl().replaceAll("/+$", "");
            return List.of(new CloudResourceDto(
                    ref == null ? connection.getId() : ref, connection.getId(), connection.getName(),
                    connection.getProvider(), connection.getLayer(), connection.getName(),
                    health.reachable() ? "ACTIVE_HEALTHY" : "OFFLINE", url, null, null, null,
                    Instant.now().toString(), health.message(), false
            ));
        }
        JsonNode projects = asArray(getJson(connection.getBaseUrl() + "/v1/projects", token));
        List<CloudResourceDto> result = new ArrayList<>();
        for (JsonNode project : projects) {
            String ref = text(project, "id", text(project, "ref", null));
            if (connection.getProjectRef() != null && !connection.getProjectRef().isBlank()
                    && !connection.getProjectRef().equals(ref)) {
                continue;
            }
            String name = text(project, "name", "Supabase project");
            result.add(new CloudResourceDto(
                    ref == null ? name : ref, connection.getId(), connection.getName(), connection.getProvider(),
                    connection.getLayer(), name, text(project, "status", "UNKNOWN").toUpperCase(Locale.ROOT),
                    ref == null ? null : "https://" + ref + ".supabase.co", null, null,
                    text(project, "region", null), text(project, "updated_at", text(project, "created_at", null)),
                    null, false
            ));
        }
        return result;
    }

    private CloudResourceDto vercelProjectResource(
            CloudConnectionEntity connection,
            String token,
            String projectId,
            String name
    ) {
        String query = "projectId=" + queryValue(projectId) + teamQuery(connection.getProjectRef());
        JsonNode deployments = arrayOrField(getJson(
                connection.getBaseUrl() + "/v6/deployments?limit=5&target=production&" + query,
                token
        ), "deployments");
        if (deployments.isEmpty()) {
            deployments = arrayOrField(getJson(
                    connection.getBaseUrl() + "/v6/deployments?limit=1&" + query,
                    token
            ), "deployments");
        }
        JsonNode latest = deployments.path(0);
        String url = text(latest, "url", null);
        if (url != null && !url.startsWith("http")) url = "https://" + url;
        JsonNode meta = latest.path("meta");
        String status = text(latest, "readyState", text(latest, "state", "UNKNOWN"))
                .toUpperCase(Locale.ROOT);
        return resource(
                connection, projectId, name, status, url,
                text(meta, "githubCommitRef", text(meta, "gitlabCommitRef", null)),
                text(meta, "githubCommitSha", text(meta, "gitlabCommitSha", null)),
                null, epochTime(latest, "createdAt"), null,
                !latest.isMissingNode() && !latest.isNull()
        );
    }

    private CloudResourceDto renderServiceResource(
            CloudConnectionEntity connection,
            JsonNode service,
            JsonNode latest,
            String name
    ) {
        String id = text(service, "id", name);
        String status = text(latest, "status", null);
        if (status == null) {
            status = service.path("suspended").asBoolean(false)
                    ? "SUSPENDED" : text(service, "status", "UNKNOWN");
        }
        String url = text(service.path("serviceDetails"), "url", null);
        if (url == null) url = text(service, "url", null);
        if (url == null && service.has("slug")) {
            url = "https://" + service.path("slug").asText() + ".onrender.com";
        }
        JsonNode commit = latest == null ? null : latest.path("commit");
        return resource(
                connection, id, name, status.toUpperCase(Locale.ROOT), url,
                text(commit, "branch", null), text(commit, "id", null), null,
                text(latest, "updatedAt", text(latest, "createdAt", null)),
                text(latest, "status", null), service.hasNonNull("id")
        );
    }

    private CloudResourceDto neonProjectResource(
            CloudConnectionEntity connection,
            String token,
            JsonNode project,
            String projectId,
            String name
    ) {
        String projectPath = connection.getBaseUrl() + "/api/v2/projects/" + pathSegment(projectId);
        JsonNode branches = arrayOrField(getJson(projectPath + "/branches", token), "branches");
        JsonNode endpoints = arrayOrField(getJson(projectPath + "/endpoints", token), "endpoints");
        String status = endpoints.isEmpty() ? "IDLE"
                : text(endpoints.path(0), "current_state", "UNKNOWN").toUpperCase(Locale.ROOT);
        String region = text(project.path("region_id"), "", null);
        long storageBytes = project.path("data_storage_bytes").asLong(
                project.path("storage_used_bytes").asLong(-1L));
        String storage = storageBytes < 0 ? null : formatBytes(storageBytes);
        String details = branches.size() + " branch(es), " + endpoints.size() + " compute endpoint(s)"
                + (storage == null ? "" : ", " + storage + " storage");
        return resource(
                connection, projectId, name, status, null,
                branches.isEmpty() ? null : text(branches.path(0), "name", null),
                null, region, text(project, "updated_at", null), details, false
        );
    }

    private CompletableFuture<CloudResourceDto> resourceTask(
            Callable<CloudResourceDto> task,
            Function<Throwable, CloudResourceDto> onFailure
    ) {
        try {
            return CompletableFuture.supplyAsync(() -> {
                        try {
                            return task.call();
                        } catch (Exception ex) {
                            throw new CompletionException(ex);
                        }
                    }, resourceExecutor)
                    .orTimeout(RESOURCE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .handle((value, error) -> error == null ? value : onFailure.apply(unwrap(error)));
        } catch (RejectedExecutionException ex) {
            return CompletableFuture.completedFuture(onFailure.apply(ex));
        }
    }

    private static List<CloudResourceDto> awaitResources(List<CompletableFuture<CloudResourceDto>> tasks) {
        CompletableFuture.allOf(tasks.toArray(CompletableFuture[]::new)).join();
        return tasks.stream().map(CompletableFuture::join).toList();
    }

    private static CloudResourceDto resource(
            CloudConnectionEntity connection,
            String id,
            String name,
            String status,
            String url,
            String branch,
            String commit,
            String region,
            String updatedAt,
            String details,
            boolean redeployable
    ) {
        return new CloudResourceDto(
                id, connection.getId(), connection.getName(), connection.getProvider(), connection.getLayer(),
                name, status, url, branch, commit, region, updatedAt, details, redeployable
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

    private JsonNode getJson(String url, String token) {
        CloudHttpTransport.HttpResult response = transport.get(url, token);
        requireSuccessful(response, "Cloud provider API request failed");
        try {
            return objectMapper.readTree(response.body());
        } catch (Exception ex) {
            throw providerError("Cloud provider returned invalid JSON");
        }
    }

    private void requireSuccessful(CloudHttpTransport.HttpResult response, String message) {
        if (!isSuccessful(response.statusCode())) {
            String detail = extractErrorDetail(response.body());
            String suffix = detail == null ? " (HTTP " + response.statusCode() + ")"
                    : " (HTTP " + response.statusCode() + ": " + detail + ")";
            throw new DccException(HttpStatus.BAD_GATEWAY, "CLOUD_PROVIDER_ERROR", message + suffix);
        }
    }

    private String extractErrorDetail(String body) {
        if (body == null || body.isBlank()) return null;
        try {
            JsonNode root = objectMapper.readTree(body);
            String msg = text(root, "message", text(root.path("error"), "message", null));
            if (msg != null) return msg.length() > 200 ? msg.substring(0, 200) + "..." : msg;
        } catch (Exception ignored) {
            // fall through to plain text snippet
        }
        String trimmed = body.trim().replaceAll("\\s+", " ");
        return trimmed.length() > 200 ? trimmed.substring(0, 200) + "..." : trimmed;
    }

    private static boolean isSupabaseManagement(String baseUrl) {
        return "api.supabase.com".equalsIgnoreCase(java.net.URI.create(baseUrl).getHost());
    }

    private static JsonNode arrayOrField(JsonNode node, String field) {
        return node.isArray() ? node : asArray(node.path(field));
    }

    private static JsonNode asArray(JsonNode node) {
        return node != null && node.isArray() ? node : node == null ? com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.arrayNode()
                : node.path("data").isArray() ? node.path("data")
                : com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.arrayNode();
    }

    private static String text(JsonNode node, String field, String fallback) {
        if (node == null || node.isMissingNode() || node.isNull()) return fallback;
        JsonNode value = field.isEmpty() ? node : node.path(field);
        return value.isMissingNode() || value.isNull() || value.asText().isBlank() ? fallback : value.asText();
    }

    private static String epochTime(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (!value.canConvertToLong()) return value.asText(null);
        try {
            return Instant.ofEpochMilli(value.asLong()).toString();
        } catch (RuntimeException ex) {
            return value.asText(null);
        }
    }

    private static String teamQuery(String teamId) {
        return teamId == null || teamId.isBlank() ? "" : "&teamId=" + queryValue(teamId);
    }

    private static String firstTeamQuery(String teamId) {
        return teamId == null || teamId.isBlank() ? "" : "?teamId=" + queryValue(teamId);
    }

    private static String queryValue(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String pathSegment(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String formatBytes(long bytes) {
        if (bytes < 1024) return bytes + " B";
        int unit = (int) (Math.log(bytes) / Math.log(1024));
        String[] units = {"B", "KB", "MB", "GB", "TB"};
        int boundedUnit = Math.min(unit, units.length - 1);
        return String.format(Locale.ROOT, "%.1f %s", bytes / Math.pow(1024, boundedUnit), units[boundedUnit]);
    }

    private static boolean isSuccessful(int status) {
        return status >= 200 && status < 300;
    }

    private static long elapsedMs(long start) {
        return Math.max(0L, (System.nanoTime() - start) / 1_000_000L);
    }

    private static String safeMessage(Throwable ex) {
        if (ex instanceof TimeoutException) return "Cloud provider request timed out";
        String message = ex.getMessage();
        return message == null || message.isBlank() ? "Request failed" : message;
    }

    private static DccException providerError(String message) {
        return new DccException(HttpStatus.BAD_GATEWAY, "CLOUD_PROVIDER_ERROR", message);
    }
}
