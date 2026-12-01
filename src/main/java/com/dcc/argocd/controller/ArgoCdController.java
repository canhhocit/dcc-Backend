package com.dcc.argocd.controller;

import com.dcc.argocd.dto.ArgoCdApplicationDto;
import com.dcc.argocd.dto.ArgoCdConnectionDto;
import com.dcc.argocd.dto.ArgoCdSyncResultDto;
import com.dcc.argocd.dto.ArgoCdTestRequest;
import com.dcc.argocd.dto.ArgoCdTestResultDto;
import com.dcc.argocd.dto.ArgoCdUpsertRequest;
import com.dcc.argocd.service.ArgoCdService;
import com.dcc.common.api.ApiResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/argocd")
public class ArgoCdController {

    private final ArgoCdService argoCdService;

    public ArgoCdController(ArgoCdService argoCdService) {
        this.argoCdService = argoCdService;
    }

    @GetMapping("/connections")
    public ApiResponse<List<ArgoCdConnectionDto>> listConnections() {
        return ApiResponse.ok(argoCdService.listConnections());
    }

    @PostMapping("/connections/test")
    public ApiResponse<ArgoCdTestResultDto> testConnection(@RequestBody ArgoCdTestRequest request) {
        return ApiResponse.ok(argoCdService.testConnection(request));
    }

    @PostMapping("/connections")
    public ResponseEntity<ApiResponse<ArgoCdConnectionDto>> createConnection(@RequestBody ArgoCdUpsertRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok(argoCdService.createConnection(request)));
    }

    @DeleteMapping("/connections/{id}")
    public ApiResponse<Map<String, Object>> deleteConnection(@PathVariable("id") String id) {
        return ApiResponse.ok(argoCdService.deleteConnection(id));
    }

    @GetMapping("/connections/{id}/applications")
    public ApiResponse<List<ArgoCdApplicationDto>> listApplications(@PathVariable("id") String id) {
        return ApiResponse.ok(argoCdService.listApplications(id));
    }

    @PostMapping("/connections/{id}/sync")
    public ApiResponse<ArgoCdSyncResultDto> syncApplication(
            @PathVariable("id") String id,
            @RequestParam("app") String appName
    ) {
        return ApiResponse.ok(argoCdService.syncApplication(id, appName));
    }
}
