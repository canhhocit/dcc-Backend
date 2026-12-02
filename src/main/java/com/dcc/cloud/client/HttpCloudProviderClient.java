package com.dcc.cloud.client;

import com.dcc.cloud.dto.CloudConnectionTestResultDto;
import com.dcc.cloud.dto.CloudResourceDto;
import com.dcc.cloud.entity.CloudConnectionEntity;
import com.dcc.common.exception.DccException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

@Component
public class HttpCloudProviderClient implements CloudProviderClient {

    private final CloudHttpTransport transport;
    private final ObjectMapper objectMapper;

    public HttpCloudProviderClient(CloudHttpTransport transport, ObjectMapper objectMapper) {
        this.transport = transport;
        this.objectMapper = objectMapper;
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
                    "{}"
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
        List<CloudResourceDto> result = new ArrayList<>();
        for (JsonNode project : projects) {
            String id = text(project, "id", text(project, "projectId", null));
            String name = text(project, "name", "Vercel project");
            JsonNode deployments = id == null ? objectMapper.createArrayNode()
                    : arrayOrField(getJson(connection.getBaseUrl() + "/v6/deployments?limit=5&target=production&projectId="
                    + queryValue(id) + teamQuery(connection.getProjectRef()), token), "deployments");
            JsonNode latest = deployments.path(0);
            String deploymentStatus = text(latest, "readyState", text(latest, "state", "UNKNOWN"));
            String status = deploymentStatus.toUpperCase(Locale.ROOT);
            String url = text(latest, "url", null);
            if (url != null && !url.startsWith("http")) url = "https://" + url;
            JsonNode meta = latest.path("meta");
            result.add(new CloudResourceDto(
                    id == null ? text(project, "name", name) : id,
                    connection.getId(), connection.getName(), connection.getProvider(), connection.getLayer(),
                    name, status, url, text(meta, "githubCommitRef", text(meta, "gitlabCommitRef", null)),
                    text(meta, "githubCommitSha", text(meta, "gitlabCommitSha", null)),
                    null, epochTime(latest, "createdAt"), null, id != null && !latest.isMissingNode() && !latest.isNull()
            ));
        }
        return result;
    }

    private List<CloudResourceDto> listRender(CloudConnectionEntity connection, String token) {
        JsonNode servicesResponse = getJson(connection.getBaseUrl() + "/v1/services?limit=100", token);
        JsonNode services = asArray(servicesResponse);
        List<CloudResourceDto> result = new ArrayList<>();
        for (JsonNode entry : services) {
            JsonNode service = entry.has("service") ? entry.path("service") : entry;
            String id = text(service, "id", null);
            String name = text(service, "name", "Render service");
            JsonNode latest = objectMapper.createObjectNode();
            if (id != null) {
                JsonNode deploys = asArray(getJson(connection.getBaseUrl() + "/v1/services/"
                        + pathSegment(id) + "/deploys?limit=5", token));
                if (deploys.size() > 0) latest = deploys.path(0).has("deploy")
                        ? deploys.path(0).path("deploy") : deploys.path(0);
            }
            String status = text(latest, "status", null);
            if (status == null) {
                status = service.path("suspended").asBoolean(false)
                        ? "SUSPENDED" : text(service, "status", "UNKNOWN");
            }
            status = status.toUpperCase(Locale.ROOT);
            String url = text(service, "serviceDetails", null);
            if (url == null) url = text(service, "url", null);
            if (url == null && service.has("slug")) url = "https://" + service.path("slug").asText() + ".onrender.com";
            result.add(new CloudResourceDto(
                    id == null ? name : id, connection.getId(), connection.getName(), connection.getProvider(),
                    connection.getLayer(), name, status, url, text(latest.path("commit"), "branch", null),
                    text(latest.path("commit"), "id", null), null,
                    text(latest, "updatedAt", text(latest, "createdAt", null)),
                    text(latest, "status", null), id != null
            ));
        }
        return result;
    }

    private List<CloudResourceDto> listNeon(CloudConnectionEntity connection, String token) {
        JsonNode response = getJson(connection.getBaseUrl() + "/api/v2/projects", token);
        JsonNode projects = arrayOrField(response, "projects");
        List<CloudResourceDto> result = new ArrayList<>();
        for (JsonNode project : projects) {
            String id = text(project, "id", text(project, "project_id", null));
            String name = text(project, "name", "Neon project");
            JsonNode branches = id == null ? objectMapper.createArrayNode() : arrayOrField(
                    getJson(connection.getBaseUrl() + "/api/v2/projects/" + pathSegment(id) + "/branches", token),
                    "branches"
            );
            JsonNode endpoints = id == null ? objectMapper.createArrayNode() : arrayOrField(
                    getJson(connection.getBaseUrl() + "/api/v2/projects/" + pathSegment(id) + "/endpoints", token),
                    "endpoints"
            );
            String endpointStatus = endpoints.size() == 0 ? "IDLE" : text(endpoints.path(0), "current_state", "UNKNOWN");
            String region = text(project.path("region_id"), "", null);
            long storageBytes = project.path("data_storage_bytes").asLong(
                    project.path("storage_used_bytes").asLong(-1L));
            String storage = storageBytes < 0 ? null : formatBytes(storageBytes);
            result.add(new CloudResourceDto(
                    id == null ? name : id, connection.getId(), connection.getName(), connection.getProvider(),
                    connection.getLayer(), name, endpointStatus.toUpperCase(Locale.ROOT), null,
                    branches.size() > 0 ? text(branches.path(0), "name", null) : null,
                    null, region, text(project, "updated_at", null),
                    branches.size() + " branch(es), " + endpoints.size() + " compute endpoint(s)"
                            + (storage == null ? "" : ", " + storage + " storage"), false
            ));
        }
        return result;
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
            throw new DccException(HttpStatus.BAD_GATEWAY, "CLOUD_PROVIDER_ERROR",
                    message + " (HTTP " + response.statusCode() + ")");
        }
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
        String message = ex.getMessage();
        return message == null || message.isBlank() ? "Request failed" : message;
    }

    private static DccException providerError(String message) {
        return new DccException(HttpStatus.BAD_GATEWAY, "CLOUD_PROVIDER_ERROR", message);
    }
}
