package com.dcc.cicd.client;

import com.dcc.cicd.dto.JenkinsBuildTriggerResultDto;
import com.dcc.cicd.dto.JenkinsConsoleDto;
import com.dcc.cicd.dto.JenkinsJobDto;
import com.dcc.cicd.dto.JenkinsTestResultDto;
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
import java.util.Base64;
import java.util.List;

@Component
public class HttpJenkinsClient implements JenkinsClient {

    private static final Duration TIMEOUT = Duration.ofSeconds(12);
    private static final int MAX_CONSOLE_CHARS = 1_000_000;

    private final ObjectMapper objectMapper;
    private final HttpClient standardClient;
    private final HttpClient insecureClient;

    public HttpJenkinsClient(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.standardClient = HttpClient.newBuilder()
                .connectTimeout(TIMEOUT)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        this.insecureClient = buildInsecureClient();
    }

    @Override
    public JenkinsTestResultDto testConnection(String baseUrl, String username, String apiToken, boolean insecureTls) {
        String root = normalizeBaseUrl(baseUrl);
        long start = System.nanoTime();
        try {
            HttpRequest req = requestBuilder(root + "/api/json?tree=nodeDescription,mode", username, apiToken)
                    .GET()
                    .build();
            HttpResponse<String> res = client(insecureTls).send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            long latencyMs = Math.max(0L, (System.nanoTime() - start) / 1_000_000L);
            String version = res.headers().firstValue("X-Jenkins").orElse(null);
            if (res.statusCode() >= 200 && res.statusCode() < 300) {
                return new JenkinsTestResultDto(true, version, latencyMs,
                        "Connected to Jenkins" + (version != null ? " " + version : ""));
            }
            if (res.statusCode() == 401 || res.statusCode() == 403) {
                return new JenkinsTestResultDto(false, version, latencyMs,
                        "Jenkins authentication failed (HTTP " + res.statusCode() + ")");
            }
            return new JenkinsTestResultDto(false, version, latencyMs,
                    "Jenkins returned HTTP " + res.statusCode());
        } catch (Exception ex) {
            long latencyMs = Math.max(0L, (System.nanoTime() - start) / 1_000_000L);
            return new JenkinsTestResultDto(false, null, latencyMs,
                    "Unable to reach Jenkins: " + safeMessage(ex));
        }
    }

    @Override
    public List<JenkinsJobDto> listJobs(String baseUrl, String username, String apiToken, boolean insecureTls) {
        String root = normalizeBaseUrl(baseUrl);
        String tree = "jobs[name,url,color,buildable,inQueue,lastBuild[number,result,building,timestamp,duration,url]]";
        String uri = root + "/api/json?tree=" + URLEncoder.encode(tree, StandardCharsets.UTF_8);
        JsonNode json = getJson(uri, username, apiToken, insecureTls);
        List<JenkinsJobDto> result = new ArrayList<>();
        JsonNode jobs = json.path("jobs");
        if (jobs.isArray()) {
            for (JsonNode node : jobs) {
                result.add(parseJob(node));
            }
        }
        return result;
    }

    @Override
    public JenkinsJobDto getJob(String baseUrl, String username, String apiToken, boolean insecureTls, String jobName) {
        String root = normalizeBaseUrl(baseUrl);
        String jobPath = encodeJobPath(jobName);
        String tree = "name,url,color,buildable,inQueue,lastBuild[number,result,building,timestamp,duration,url]";
        String uri = root + jobPath + "/api/json?tree=" + URLEncoder.encode(tree, StandardCharsets.UTF_8);
        JsonNode node = getJson(uri, username, apiToken, insecureTls);
        return parseJob(node);
    }

    @Override
    public JenkinsConsoleDto getBuildConsole(
            String baseUrl,
            String username,
            String apiToken,
            boolean insecureTls,
            String jobName,
            int buildNumber,
            long startOffset
    ) {
        String root = normalizeBaseUrl(baseUrl);
        String jobPath = encodeJobPath(jobName);
        long safeStart = Math.max(0L, startOffset);

        String buildInfoUri = root + jobPath + "/" + buildNumber + "/api/json?tree=building,result";
        JsonNode buildJson = getJson(buildInfoUri, username, apiToken, insecureTls);
        boolean building = buildJson.path("building").asBoolean(false);
        String result = buildJson.path("result").isNull() ? null : buildJson.path("result").asText(null);

        String consoleUri = root + jobPath + "/" + buildNumber + "/logText/progressiveText?start=" + safeStart;
        HttpRequest req = requestBuilder(consoleUri, username, apiToken).GET().build();
        try {
            HttpResponse<String> res = client(insecureTls).send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (res.statusCode() < 200 || res.statusCode() >= 300) {
                throw new DccException(HttpStatus.BAD_GATEWAY, "JENKINS_API_ERROR",
                        "Jenkins console returned HTTP " + res.statusCode());
            }
            String body = res.body() != null ? res.body() : "";
            if (body.length() > MAX_CONSOLE_CHARS) {
                body = body.substring(body.length() - MAX_CONSOLE_CHARS);
            }
            long nextStart = res.headers().firstValue("X-Text-Size")
                    .map(v -> {
                        try {
                            return Long.parseLong(v.trim());
                        } catch (NumberFormatException e) {
                            return safeStart;
                        }
                    })
                    .orElse(safeStart);
            boolean moreData = res.headers().firstValue("X-More-Data")
                    .map(v -> "true".equalsIgnoreCase(v.trim()))
                    .orElse(building);

            return new JenkinsConsoleDto(jobName, buildNumber, body, nextStart, moreData, building, result);
        } catch (DccException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new DccException(HttpStatus.BAD_GATEWAY, "JENKINS_API_ERROR",
                    "Failed to fetch Jenkins console: " + safeMessage(ex));
        }
    }

    @Override
    public JenkinsBuildTriggerResultDto triggerBuild(
            String connectionId,
            String baseUrl,
            String username,
            String apiToken,
            boolean insecureTls,
            String jobName
    ) {
        String root = normalizeBaseUrl(baseUrl);
        String jobPath = encodeJobPath(jobName);
        HttpClient http = client(insecureTls);

        String crumbField = null;
        String crumbValue = null;
        List<String> sessionCookies = List.of();
        try {
            HttpRequest crumbReq = requestBuilder(root + "/crumbIssuer/api/json", username, apiToken).GET().build();
            HttpResponse<String> crumbRes = http.send(crumbReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (crumbRes.statusCode() == 200) {
                JsonNode crumbNode = objectMapper.readTree(crumbRes.body());
                crumbField = crumbNode.path("crumbRequestField").asText(null);
                crumbValue = crumbNode.path("crumb").asText(null);
                sessionCookies = crumbRes.headers().allValues("Set-Cookie").stream()
                        .map(c -> c.split(";", 2)[0].trim())
                        .filter(c -> !c.isEmpty())
                        .toList();
            }
        } catch (Exception ignored) {
            // Crumb issuer may be disabled or optional with API tokens
        }

        try {
            HttpResponse<String> res = sendBuildPost(http, root + jobPath + "/build", username, apiToken,
                    crumbField, crumbValue, sessionCookies);
            if (res.statusCode() == 400 || res.statusCode() == 405) {
                // Parameterized Jenkins jobs often reject /build and require /buildWithParameters
                res = sendBuildPost(http, root + jobPath + "/buildWithParameters", username, apiToken,
                        crumbField, crumbValue, sessionCookies);
            }
            if (res.statusCode() >= 200 && res.statusCode() < 300) {
                String queueLoc = res.headers().firstValue("Location").orElse(null);
                return new JenkinsBuildTriggerResultDto(connectionId, jobName, true, queueLoc,
                        "Build queued for job '" + jobName + "'");
            }
            throw new DccException(HttpStatus.BAD_GATEWAY, "JENKINS_BUILD_FAILED",
                    "Jenkins rejected build trigger (HTTP " + res.statusCode() + ")");
        } catch (DccException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new DccException(HttpStatus.BAD_GATEWAY, "JENKINS_BUILD_FAILED",
                    "Failed to trigger Jenkins build: " + safeMessage(ex));
        }
    }

    @Override
    public HealthProbeResult probeHttpHealth(String healthUrl) {
        if (healthUrl == null || healthUrl.isBlank()) {
            return new HealthProbeResult(false, null, false, 0L, null);
        }
        long start = System.nanoTime();
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(healthUrl.trim()))
                    .timeout(Duration.ofSeconds(8))
                    .GET()
                    .build();
            HttpResponse<String> res = standardClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            long latencyMs = Math.max(0L, (System.nanoTime() - start) / 1_000_000L);
            String body = res.body() != null ? res.body().trim() : "";
            String snippet = body.length() > 300 ? body.substring(0, 300) + "..." : body;
            boolean healthy = res.statusCode() >= 200 && res.statusCode() < 300;
            return new HealthProbeResult(true, res.statusCode(), healthy, latencyMs, snippet);
        } catch (Exception ex) {
            long latencyMs = Math.max(0L, (System.nanoTime() - start) / 1_000_000L);
            return new HealthProbeResult(true, null, false, latencyMs, safeMessage(ex));
        }
    }

    private HttpResponse<String> sendBuildPost(
            HttpClient http,
            String url,
            String username,
            String apiToken,
            String crumbField,
            String crumbValue,
            List<String> sessionCookies
    ) throws IOException, InterruptedException {
        HttpRequest.Builder buildReq = requestBuilder(url, username, apiToken)
                .POST(HttpRequest.BodyPublishers.noBody());
        if (crumbField != null && !crumbField.isBlank() && crumbValue != null) {
            buildReq.header(crumbField, crumbValue);
        }
        if (!sessionCookies.isEmpty()) {
            buildReq.header("Cookie", String.join("; ", sessionCookies));
        }
        return http.send(buildReq.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private JsonNode getJson(String uri, String username, String apiToken, boolean insecureTls) {
        HttpRequest req = requestBuilder(uri, username, apiToken).GET().build();
        try {
            HttpResponse<String> res = client(insecureTls).send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (res.statusCode() < 200 || res.statusCode() >= 300) {
                throw new DccException(HttpStatus.BAD_GATEWAY, "JENKINS_API_ERROR",
                        "Jenkins API returned HTTP " + res.statusCode());
            }
            return objectMapper.readTree(res.body());
        } catch (DccException ex) {
            throw ex;
        } catch (IOException ex) {
            throw new DccException(HttpStatus.BAD_GATEWAY, "JENKINS_API_ERROR",
                    "Failed to parse Jenkins response: " + safeMessage(ex));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new DccException(HttpStatus.BAD_GATEWAY, "JENKINS_API_ERROR", "Jenkins request interrupted");
        }
    }

    private HttpRequest.Builder requestBuilder(String uri, String username, String apiToken) {
        String creds = (username != null ? username : "") + ":" + (apiToken != null ? apiToken : "");
        String authHeader = "Basic " + Base64.getEncoder().encodeToString(creds.getBytes(StandardCharsets.UTF_8));
        return HttpRequest.newBuilder()
                .uri(URI.create(uri))
                .timeout(TIMEOUT)
                .header("Authorization", authHeader)
                .header("Accept", "application/json");
    }

    private HttpClient client(boolean insecureTls) {
        return insecureTls ? insecureClient : standardClient;
    }

    private JenkinsJobDto parseJob(JsonNode node) {
        JsonNode last = node.path("lastBuild");
        boolean hasLast = !last.isMissingNode() && !last.isNull() && last.has("number");
        return new JenkinsJobDto(
                node.path("name").asText(""),
                node.path("url").asText(""),
                node.path("color").asText(""),
                node.path("buildable").asBoolean(true),
                node.path("inQueue").asBoolean(false),
                hasLast ? last.path("number").asInt() : null,
                hasLast && !last.path("result").isNull() ? last.path("result").asText(null) : null,
                hasLast && last.path("building").asBoolean(false),
                hasLast && last.has("timestamp") ? last.path("timestamp").asLong() : null,
                hasLast && last.has("duration") ? last.path("duration").asLong() : null,
                hasLast ? last.path("url").asText(null) : null
        );
    }

    private static String normalizeBaseUrl(String baseUrl) {
        String trimmed = baseUrl == null ? "" : baseUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static String encodeJobPath(String jobName) {
        StringBuilder sb = new StringBuilder();
        for (String segment : jobName.split("/")) {
            if (!segment.isBlank()) {
                sb.append("/job/").append(URLEncoder.encode(segment.trim(), StandardCharsets.UTF_8).replace("+", "%20"));
            }
        }
        return sb.toString();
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
