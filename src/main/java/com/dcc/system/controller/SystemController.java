package com.dcc.system.controller;

import com.dcc.common.api.ApiResponse;
import com.dcc.environment.metrics.SshLinuxSystemMetricsProvider;
import com.dcc.environment.service.EnvironmentService;
import com.dcc.system.dto.SystemHealthDto;
import com.dcc.system.dto.SystemMetricsSnapshot;
import com.dcc.system.dto.SystemOverviewDto;
import com.dcc.system.service.SystemMonitoringService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/system")
public class SystemController {

    private final SystemMonitoringService systemMonitoringService;
    private final SshLinuxSystemMetricsProvider remoteMetricsProvider;
    private final EnvironmentService environmentService;
    private final ObjectMapper objectMapper;

    @Value("${wifi.portal.site-info-url:https://wifi-haiphong-uat.duckdns.org/site-info.json}")
    private String portalSiteInfoUrl;

    // Cache for portal site check (10 seconds TTL)
    private static class SiteCheckCache {
        Map<String, Object> lastResult;
        LocalDateTime lastCheck;
        static final Duration CACHE_TTL = Duration.ofSeconds(10);

        boolean isValid() {
            return lastResult != null
                    && lastCheck != null
                    && Duration.between(lastCheck, LocalDateTime.now()).compareTo(CACHE_TTL) < 0;
        }

        void update(Map<String, Object> result) {
            this.lastResult = result;
            this.lastCheck = LocalDateTime.now();
        }
    }

    private final SiteCheckCache siteCheckCache = new SiteCheckCache();

    public SystemController(
            SystemMonitoringService systemMonitoringService,
            SshLinuxSystemMetricsProvider remoteMetricsProvider,
            EnvironmentService environmentService,
            ObjectMapper objectMapper
    ) {
        this.systemMonitoringService = systemMonitoringService;
        this.remoteMetricsProvider = remoteMetricsProvider;
        this.environmentService = environmentService;
        this.objectMapper = objectMapper;
    }

    @GetMapping("/health")
    public ApiResponse<SystemHealthDto> health() {
        return ApiResponse.ok(systemMonitoringService.getHealth());
    }

    @GetMapping("/overview")
    public ApiResponse<SystemOverviewDto> overview(
            @RequestParam(name = "envId", defaultValue = "local") String envId
    ) {
        if (environmentService.isLocal(envId)) {
            return ApiResponse.ok(systemMonitoringService.getOverview());
        }
        return ApiResponse.ok(remoteMetricsProvider.getOverview(envId.trim()));
    }

    @GetMapping("/history")
    public ApiResponse<List<SystemMetricsSnapshot>> history(
            @RequestParam(defaultValue = "60") int limit,
            @RequestParam(name = "envId", defaultValue = "local") String envId
    ) {
        if (environmentService.isLocal(envId)) {
            return ApiResponse.ok(systemMonitoringService.getHistory(limit));
        }
        return ApiResponse.ok(remoteMetricsProvider.getHistory(envId.trim(), limit));
    }

    @GetMapping(value = "/metrics/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamMetrics(
            @RequestParam(name = "envId", defaultValue = "local") String envId
    ) {
        if (environmentService.isLocal(envId)) {
            return systemMonitoringService.subscribeMetrics();
        }
        return remoteMetricsProvider.subscribeMetrics(envId.trim());
    }

    /**
     * Proxy to /site-info.json on portal to avoid CORS.
     * DCC frontend calls this endpoint instead of direct cross-origin request.
     * Returns cached result if available within 10 seconds.
     */
    @GetMapping("/portal-site")
    public ApiResponse<Map<String, Object>> portalSite() {
        // Return cached result if still valid
        synchronized (siteCheckCache) {
            if (siteCheckCache.isValid()) {
                Map<String, Object> cached = new HashMap<>(siteCheckCache.lastResult);
                cached.put("cached", true);
                return ApiResponse.ok(cached);
            }
        }

        // Perform fresh check
        Map<String, Object> result = performSiteCheck();

        synchronized (siteCheckCache) {
            siteCheckCache.update(result);
        }

        return ApiResponse.ok(result);
    }

    private Map<String, Object> performSiteCheck() {
        try {
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(5))
                    .build();

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(portalSiteInfoUrl))
                    .timeout(Duration.ofSeconds(8))
                    .GET()
                    .build();

            long startTime = System.currentTimeMillis();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            long latency = System.currentTimeMillis() - startTime;

            if (response.statusCode() == 200) {
                try {
                    JsonNode root = objectMapper.readTree(response.body());

                    Map<String, Object> result = new HashMap<>();
                    result.put("site", root.has("site") ? root.get("site").asText() : "unknown");
                    result.put("reachable", true);
                    result.put("httpStatus", response.statusCode());
                    result.put("latencyMs", latency);

                    if (root.has("timestamp")) {
                        result.put("timestamp", root.get("timestamp").asText());
                    }
                    if (root.has("failoverAt")) {
                        result.put("failoverAt", root.get("failoverAt").asText());
                    }
                    if (root.has("failbackAt")) {
                        result.put("failbackAt", root.get("failbackAt").asText());
                    }
                    if (root.has("backend")) {
                        result.put("backend", root.get("backend").asText());
                    }

                    return result;
                } catch (Exception parseError) {
                    // JSON parsing failed - return raw body
                    Map<String, Object> errorResult = new HashMap<>();
                    errorResult.put("site", "unknown");
                    errorResult.put("reachable", false);
                    errorResult.put("error", "Invalid JSON: " + parseError.getMessage());
                    errorResult.put("httpStatus", response.statusCode());
                    errorResult.put("latencyMs", latency);
                    return errorResult;
                }
            }

            Map<String, Object> errorResult = new HashMap<>();
            errorResult.put("site", "unknown");
            errorResult.put("reachable", false);
            errorResult.put("httpStatus", response.statusCode());
            errorResult.put("latencyMs", latency);
            return errorResult;

        } catch (SocketTimeoutException | HttpTimeoutException e) {
            Map<String, Object> timeoutResult = new HashMap<>();
            timeoutResult.put("site", "unknown");
            timeoutResult.put("reachable", false);
            timeoutResult.put("error", "Connection timeout");
            return timeoutResult;
        } catch (Exception e) {
            Map<String, Object> errorResult = new HashMap<>();
            errorResult.put("site", "unknown");
            errorResult.put("reachable", false);
            errorResult.put("error", e.getMessage());
            return errorResult;
        }
    }
}
