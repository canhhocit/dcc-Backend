package com.dcc.analytics.api;

import com.dcc.analytics.dto.ApiMonitoringSummaryDto;
import com.dcc.analytics.dto.PortalAnalyticsSummaryDto;
import com.dcc.analytics.dto.PortalApiTelemetryRequest;
import com.dcc.analytics.dto.PortalEventRequest;
import com.dcc.analytics.service.PortalAnalyticsService;
import com.dcc.common.api.ApiResponse;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/portal-analytics")
public class PortalAnalyticsController {

    private final PortalAnalyticsService service;

    public PortalAnalyticsController(PortalAnalyticsService service) {
        this.service = service;
    }

    /** Existing endpoint — page-view / generic event collection. Contract unchanged. */
    @CrossOrigin(origins = "*")
    @PostMapping("/collect")
    public ApiResponse<Void> collect(@RequestBody(required = false) PortalEventRequest request) {
        service.collect(request);
        return ApiResponse.ok(null);
    }

    /** New endpoint — structured API request telemetry from WiFi portal frontend. */
    @CrossOrigin(origins = "*")
    @PostMapping("/collect-api")
    public ApiResponse<Void> collectApi(@RequestBody(required = false) PortalApiTelemetryRequest request) {
        service.collectApiRequest(request);
        return ApiResponse.ok(null);
    }

    /** Existing endpoint — page-view / action summary. Contract unchanged. */
    @GetMapping("/summary")
    public ApiResponse<PortalAnalyticsSummaryDto> summary(
            @RequestParam(name = "app", required = false) String app,
            @RequestParam(name = "minutes", defaultValue = "60") int minutes
    ) {
        return ApiResponse.ok(service.getSummary(app, minutes));
    }

    /** New endpoint — API monitoring aggregate metrics. */
    @GetMapping("/api-summary")
    public ApiResponse<ApiMonitoringSummaryDto> apiSummary(
            @RequestParam(name = "minutes", defaultValue = "60") int minutes
    ) {
        return ApiResponse.ok(service.getApiSummary(minutes));
    }

    @DeleteMapping("/clear")
    public ApiResponse<Void> clear() {
        service.clear();
        return ApiResponse.ok(null);
    }
}
