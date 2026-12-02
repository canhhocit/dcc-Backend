package com.dcc.cloud.controller;

import com.dcc.cloud.dto.CloudActionResultDto;
import com.dcc.cloud.dto.CloudConnectionDto;
import com.dcc.cloud.dto.CloudConnectionTestRequest;
import com.dcc.cloud.dto.CloudConnectionTestResultDto;
import com.dcc.cloud.dto.CloudConnectionUpsertRequest;
import com.dcc.cloud.dto.CloudResourceDto;
import com.dcc.cloud.service.CloudConnectionService;
import com.dcc.common.api.ApiResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping({"/api/v1/cloud", "/api/cloud"})
public class CloudConnectionController {

    private final CloudConnectionService service;

    public CloudConnectionController(CloudConnectionService service) {
        this.service = service;
    }

    @GetMapping("/connections")
    public ApiResponse<List<CloudConnectionDto>> listConnections(
            @RequestParam(required = false) String layer,
            @RequestParam(required = false) String provider
    ) {
        return ApiResponse.ok(service.listConnections(layer, provider));
    }

    @PostMapping("/connections/test")
    public ApiResponse<CloudConnectionTestResultDto> testNewConnection(
            @RequestBody CloudConnectionTestRequest request
    ) {
        return ApiResponse.ok(service.testConnection(request));
    }

    @PostMapping("/connections")
    public ResponseEntity<ApiResponse<CloudConnectionDto>> createConnection(
            @RequestBody CloudConnectionUpsertRequest request
    ) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok(service.createConnection(request)));
    }

    @PutMapping("/connections/{id}")
    public ApiResponse<CloudConnectionDto> updateConnection(
            @PathVariable String id,
            @RequestBody CloudConnectionUpsertRequest request
    ) {
        return ApiResponse.ok(service.updateConnection(id, request));
    }

    @DeleteMapping("/connections/{id}")
    public ApiResponse<Map<String, Object>> deleteConnection(@PathVariable String id) {
        return ApiResponse.ok(service.deleteConnection(id));
    }

    @PostMapping("/connections/{id}/test")
    public ApiResponse<CloudConnectionTestResultDto> testConnection(
            @PathVariable String id,
            @RequestBody(required = false) CloudConnectionTestRequest request
    ) {
        CloudConnectionTestRequest withId = request == null
                ? new CloudConnectionTestRequest(id, null, null, null, null, null, null, null)
                : new CloudConnectionTestRequest(id, request.name(), request.provider(), request.layer(),
                request.baseUrl(), request.projectRef(), request.apiToken(), request.healthCheckUrl());
        return ApiResponse.ok(service.testConnection(withId));
    }

    @GetMapping("/resources")
    public ApiResponse<List<CloudResourceDto>> listResources(
            @RequestParam(required = false) String layer,
            @RequestParam(required = false) String provider
    ) {
        return ApiResponse.ok(service.listResources(layer, provider));
    }

    @PostMapping("/connections/{id}/resources/{resourceId}/redeploy")
    public ApiResponse<CloudActionResultDto> redeploy(
            @PathVariable String id,
            @PathVariable String resourceId
    ) {
        return ApiResponse.ok(service.redeploy(id, resourceId));
    }

    @PostMapping("/connections/{id}/health-check")
    public ApiResponse<CloudConnectionTestResultDto> healthCheck(@PathVariable String id) {
        return ApiResponse.ok(service.healthCheck(id));
    }
}
