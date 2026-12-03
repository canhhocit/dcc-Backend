package com.dcc.system.controller;

import com.dcc.common.api.ApiResponse;
import com.dcc.environment.metrics.SshLinuxSystemMetricsProvider;
import com.dcc.environment.service.EnvironmentService;
import com.dcc.system.dto.SystemHealthDto;
import com.dcc.system.dto.SystemMetricsSnapshot;
import com.dcc.system.dto.SystemOverviewDto;
import com.dcc.system.service.SystemMonitoringService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/system")
public class SystemController {

    private final SystemMonitoringService systemMonitoringService;
    private final SshLinuxSystemMetricsProvider remoteMetricsProvider;
    private final EnvironmentService environmentService;

    @Value("${wifi.portal.site-info-url:https://wifi-haiphong-uat.duckdns.org/site-info.json}")
    private String portalSiteInfoUrl;

    public SystemController(
            SystemMonitoringService systemMonitoringService,
            SshLinuxSystemMetricsProvider remoteMetricsProvider,
            EnvironmentService environmentService
    ) {
        this.systemMonitoringService = systemMonitoringService;
        this.remoteMetricsProvider = remoteMetricsProvider;
        this.environmentService = environmentService;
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
     * Proxy tới /site-info.json trên portal để tránh CORS.
     * DCC frontend gọi endpoint này thay vì gọi thẳng cross-origin.
     */
    @GetMapping("/portal-site")
    public ApiResponse<Map<String, Object>> portalSite() {
        try {
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(5))
                    .build();
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(portalSiteInfoUrl))
                    .timeout(Duration.ofSeconds(8))
                    .GET()
                    .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200) {
                // Parse JSON đơn giản — chỉ cần field "site"
                String body = response.body().trim();
                String site = "unknown";
                if (body.contains("\"site\"")) {
                    int idx = body.indexOf("\"site\"");
                    int colon = body.indexOf(':', idx);
                    int q1 = body.indexOf('"', colon);
                    int q2 = body.indexOf('"', q1 + 1);
                    if (q1 >= 0 && q2 > q1) {
                        site = body.substring(q1 + 1, q2);
                    }
                }
                return ApiResponse.ok(Map.of("site", site, "reachable", true));
            }
            return ApiResponse.ok(Map.of("site", "unknown", "reachable", false, "httpStatus", response.statusCode()));
        } catch (Exception e) {
            return ApiResponse.ok(Map.of("site", "unknown", "reachable", false, "error", e.getMessage()));
        }
    }
}
