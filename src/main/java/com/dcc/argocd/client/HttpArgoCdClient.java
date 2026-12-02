package com.dcc.argocd.client;

import com.dcc.argocd.dto.ArgoCdApplicationDto;
import com.dcc.argocd.dto.ArgoCdSyncResultDto;
import com.dcc.argocd.dto.ArgoCdTestResultDto;
import com.dcc.common.exception.DccException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

@Component
public class HttpArgoCdClient implements ArgoCdClient {

    private static final Duration TIMEOUT = Duration.ofSeconds(12);

    private final ObjectMapper objectMapper;
    private final HttpClient standardClient;
    private final HttpClient insecureClient;

    public HttpArgoCdClient(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.standardClient = HttpClient.newBuilder()
                .connectTimeout(TIMEOUT)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        this.insecureClient = buildInsecureClient();
    }

    @Override
    public String createSession(String baseUrl, String username, String password, boolean insecureTls) {
        String root = normalizeBaseUrl(baseUrl);
        try {
            String payload = objectMapper.writeValueAsString(
                    java.util.Map.of("username", username, "password", password)
            );
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(root + "/api/v1/session"))
                    .timeout(TIMEOUT)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> res = client(insecureTls).send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (res.statusCode() >= 200 && res.statusCode() < 300) {
                JsonNode json = objectMapper.readTree(res.body());
                String token = json.path("token").asText("");
                if (token.isBlank()) {
                    throw new DccException(HttpStatus.BAD_GATEWAY, "ARGOCD_AUTH_ERROR",
                            "ArgoCD session response did not contain a token");
                }
                return token;
            }
            if (res.statusCode() == 401 || res.statusCode() == 403) {
                throw new DccException(HttpStatus.BAD_GATEWAY, "ARGOCD_AUTH_ERROR",
                        "ArgoCD login failed: invalid username or password (HTTP " + res.statusCode() + ")");
            }
            throw new DccException(HttpStatus.BAD_GATEWAY, "ARGOCD_API_ERROR",
                    "ArgoCD session login failed (HTTP " + res.statusCode() + ")");
        } catch (DccException ex) {
            throw ex;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new DccException(HttpStatus.BAD_GATEWAY, "ARGOCD_API_ERROR", "ArgoCD login interrupted");
        } catch (Exception ex) {
            throw new DccException(HttpStatus.BAD_GATEWAY, "ARGOCD_API_ERROR",
                    "Unable to reach ArgoCD for login: " + safeMessage(ex));
        }
    }

    @Override
    public ArgoCdTestResultDto testConnection(String baseUrl, String token, boolean insecureTls) {
        String root = normalizeBaseUrl(baseUrl);
        long start = System.nanoTime();
        try {
            HttpRequest req = requestBuilder(root + "/api/version", token).GET().build();
            HttpResponse<String> res = client(insecureTls).send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            long latencyMs = Math.max(0L, (System.nanoTime() - start) / 1_000_000L);
            if (res.statusCode() >= 200 && res.statusCode() < 300) {
                JsonNode json = objectMapper.readTree(res.body());
                String version = json.path("Version").asText(null);
                return new ArgoCdTestResultDto(true, version, latencyMs,
                        "Connected to ArgoCD" + (version != null ? " " + version : ""));
            }
            if (res.statusCode() == 401 || res.statusCode() == 403) {
                return new ArgoCdTestResultDto(false, null, latencyMs,
                        "ArgoCD authentication failed (HTTP " + res.statusCode() + ")");
            }
            return new ArgoCdTestResultDto(false, null, latencyMs, "ArgoCD returned HTTP " + res.statusCode());
        } catch (Exception ex) {
            long latencyMs = Math.max(0L, (System.nanoTime() - start) / 1_000_000L);
            return new ArgoCdTestResultDto(false, null, latencyMs,
                    "Unable to reach ArgoCD: " + safeMessage(ex));
        }
    }

    @Override
    public List<ArgoCdApplicationDto> listApplications(String baseUrl, String token, boolean insecureTls) {
        String root = normalizeBaseUrl(baseUrl);
        HttpRequest req = requestBuilder(root + "/api/v1/applications", token).GET().build();
        try {
            HttpResponse<String> res = client(insecureTls).send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (res.statusCode() == 401 || res.statusCode() == 403) {
                throw new DccException(HttpStatus.BAD_GATEWAY, "ARGOCD_AUTH_ERROR",
                        "ArgoCD authentication failed (HTTP " + res.statusCode() + ")");
            }
            if (res.statusCode() < 200 || res.statusCode() >= 300) {
                throw new DccException(HttpStatus.BAD_GATEWAY, "ARGOCD_API_ERROR",
                        "ArgoCD API returned HTTP " + res.statusCode());
            }
            JsonNode rootNode = objectMapper.readTree(res.body());
            JsonNode items = rootNode.path("items");
            List<ArgoCdApplicationDto> apps = new ArrayList<>();
            if (items.isArray()) {
                for (JsonNode item : items) {
                    apps.add(parseApp(item));
                }
            }
            return apps;
        } catch (DccException ex) {
            throw ex;
        } catch (IOException ex) {
            throw new DccException(HttpStatus.BAD_GATEWAY, "ARGOCD_API_ERROR",
                    "Failed to parse ArgoCD response: " + safeMessage(ex));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new DccException(HttpStatus.BAD_GATEWAY, "ARGOCD_API_ERROR", "ArgoCD request interrupted");
        }
    }

    @Override
    public ArgoCdSyncResultDto syncApplication(
            String connectionId,
            String baseUrl,
            String token,
            boolean insecureTls,
            String appName
    ) {
        String root = normalizeBaseUrl(baseUrl);
        String encodedApp = URLEncoder.encode(appName, StandardCharsets.UTF_8).replace("+", "%20");
        HttpRequest req = requestBuilder(root + "/api/v1/applications/" + encodedApp + "/sync", token)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{}"))
                .build();
        try {
            HttpResponse<String> res = client(insecureTls).send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (res.statusCode() >= 200 && res.statusCode() < 300) {
                return new ArgoCdSyncResultDto(connectionId, appName, true,
                        "Triggered sync for ArgoCD application '" + appName + "'");
            }
            if (res.statusCode() == 401 || res.statusCode() == 403) {
                throw new DccException(HttpStatus.BAD_GATEWAY, "ARGOCD_AUTH_ERROR",
                        "ArgoCD authentication failed during sync (HTTP " + res.statusCode() + ")");
            }
            throw new DccException(HttpStatus.BAD_GATEWAY, "ARGOCD_SYNC_FAILED",
                    "ArgoCD rejected sync (HTTP " + res.statusCode() + ")");
        } catch (DccException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new DccException(HttpStatus.BAD_GATEWAY, "ARGOCD_SYNC_FAILED",
                    "Failed to sync ArgoCD application: " + safeMessage(ex));
        }
    }

    private ArgoCdApplicationDto parseApp(JsonNode item) {
        JsonNode meta = item.path("metadata");
        JsonNode spec = item.path("spec");
        JsonNode source = spec.path("source");
        JsonNode dest = spec.path("destination");
        JsonNode status = item.path("status");
        JsonNode sync = status.path("sync");
        JsonNode health = status.path("health");
        JsonNode op = status.path("operationState");

        return new ArgoCdApplicationDto(
                meta.path("name").asText(""),
                spec.path("project").asText("default"),
                dest.path("namespace").asText(""),
                source.path("repoURL").asText(""),
                source.path("path").asText(""),
                source.path("targetRevision").asText("HEAD"),
                sync.path("status").asText("Unknown"),
                health.path("status").asText("Unknown"),
                sync.path("revision").asText(""),
                op.path("phase").asText("")
        );
    }

    private HttpRequest.Builder requestBuilder(String uri, String token) {
        return HttpRequest.newBuilder()
                .uri(URI.create(uri))
                .timeout(TIMEOUT)
                .header("Authorization", "Bearer " + (token != null ? token : ""))
                .header("Accept", "application/json");
    }

    private HttpClient client(boolean insecureTls) {
        return insecureTls ? insecureClient : standardClient;
    }

    private static String normalizeBaseUrl(String baseUrl) {
        String trimmed = baseUrl == null ? "" : baseUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static String safeMessage(Throwable ex) {
        String msg = ex.getMessage();
        return (msg == null || msg.isBlank()) ? ex.getClass().getSimpleName() : msg.trim();
    }

    private static HttpClient buildInsecureClient() {
        try {
            TrustManager[] trustAll = new TrustManager[]{
                    new X509TrustManager() {
                        @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
                        @Override public void checkClientTrusted(X509Certificate[] certs, String authType) {}
                        @Override public void checkServerTrusted(X509Certificate[] certs, String authType) {}
                    }
            };
            SSLContext ssl = SSLContext.getInstance("TLS");
            ssl.init(null, trustAll, new SecureRandom());
            return HttpClient.newBuilder()
                    .sslContext(ssl)
                    .connectTimeout(TIMEOUT)
                    .followRedirects(HttpClient.Redirect.NORMAL)
                    .build();
        } catch (Exception ex) {
            return HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
        }
    }
}
