package com.dcc.environment.api;

import com.dcc.common.api.ApiResponse;
import com.dcc.environment.dto.DiscoveredVmDto;
import com.dcc.environment.dto.EnvironmentDeleteResultDto;
import com.dcc.environment.dto.EnvironmentDto;
import com.dcc.environment.dto.EnvironmentTestRequest;
import com.dcc.environment.dto.EnvironmentTestResultDto;
import com.dcc.environment.dto.EnvironmentUpsertRequest;
import com.dcc.environment.dto.ImportDiscoveredVmRequest;
import com.dcc.environment.dto.VmTelemetryDto;
import com.dcc.environment.service.EnvironmentService;
import com.dcc.environment.service.RootServerHealthMonitorService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/environments")
public class EnvironmentController {

    private final EnvironmentService environmentService;
    private final RootServerHealthMonitorService rootServerHealthMonitorService;

    public EnvironmentController(
            EnvironmentService environmentService,
            RootServerHealthMonitorService rootServerHealthMonitorService
    ) {
        this.environmentService = environmentService;
        this.rootServerHealthMonitorService = rootServerHealthMonitorService;
    }

    @GetMapping
    public ApiResponse<List<EnvironmentDto>> listEnvironments() {
        return ApiResponse.ok(environmentService.listEnvironments());
    }

    @PostMapping("/test")
    public ApiResponse<EnvironmentTestResultDto> testConnection(@RequestBody EnvironmentTestRequest request) {
        return ApiResponse.ok(environmentService.testConnection(request));
    }

    @PostMapping
    public ResponseEntity<ApiResponse<EnvironmentDto>> createEnvironment(@RequestBody EnvironmentUpsertRequest request) {
        EnvironmentDto created = environmentService.createEnvironment(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok(created));
    }

    @PutMapping("/{id}")
    public ApiResponse<EnvironmentDto> updateEnvironment(
            @PathVariable("id") String id,
            @RequestBody EnvironmentUpsertRequest request
    ) {
        return ApiResponse.ok(environmentService.updateEnvironment(id, request));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<EnvironmentDeleteResultDto> deleteEnvironment(@PathVariable("id") String id) {
        return ApiResponse.ok(environmentService.deleteEnvironment(id));
    }

    @PutMapping("/{id}/pinned-services")
    public ApiResponse<EnvironmentDto> updatePinnedServices(
            @PathVariable("id") String id,
            @RequestBody List<String> pinnedServices
    ) {
        return ApiResponse.ok(environmentService.updatePinnedServices(id, pinnedServices));
    }

    @GetMapping("/{id}/discover-vms")
    public ApiResponse<List<DiscoveredVmDto>> discoverVms(@PathVariable("id") String id) {
        return ApiResponse.ok(environmentService.discoverVms(id));
    }

    @PostMapping("/{id}/import-vm")
    public ResponseEntity<ApiResponse<EnvironmentDto>> importDiscoveredVm(
            @PathVariable("id") String id,
            @RequestBody ImportDiscoveredVmRequest request
    ) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok(environmentService.importDiscoveredVm(id, request)));
    }

    @GetMapping("/{id}/vm-telemetry")
    public ApiResponse<List<VmTelemetryDto>> getVmTelemetry(@PathVariable("id") String id) {
        return ApiResponse.ok(environmentService.getVmTelemetry(id));
    }

    @GetMapping(path = "/status-stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamRootServerStatus() {
        return rootServerHealthMonitorService.subscribe();
    }
}
