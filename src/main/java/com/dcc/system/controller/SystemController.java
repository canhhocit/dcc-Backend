package com.dcc.system.controller;

import com.dcc.common.api.ApiResponse;
import com.dcc.system.dto.SystemHealthDto;
import com.dcc.system.dto.SystemMetricsSnapshot;
import com.dcc.system.dto.SystemOverviewDto;
import com.dcc.system.service.SystemMonitoringService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;

@RestController
@RequestMapping("/api/v1/system")
public class SystemController {

    private final SystemMonitoringService systemMonitoringService;

    public SystemController(SystemMonitoringService systemMonitoringService) {
        this.systemMonitoringService = systemMonitoringService;
    }

    @GetMapping("/health")
    public ApiResponse<SystemHealthDto> health() {
        return ApiResponse.ok(systemMonitoringService.getHealth());
    }

    @GetMapping("/overview")
    public ApiResponse<SystemOverviewDto> overview() {
        return ApiResponse.ok(systemMonitoringService.getOverview());
    }

    @GetMapping("/history")
    public ApiResponse<List<SystemMetricsSnapshot>> history(
            @RequestParam(defaultValue = "60") int limit
    ) {
        return ApiResponse.ok(systemMonitoringService.getHistory(limit));
    }

    @GetMapping(value = "/metrics/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamMetrics() {
        return systemMonitoringService.subscribeMetrics();
    }
}
