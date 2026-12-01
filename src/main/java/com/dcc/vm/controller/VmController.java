package com.dcc.vm.controller;

import com.dcc.common.api.ApiResponse;
import com.dcc.vm.dto.VmLogsDto;
import com.dcc.vm.dto.VmServiceDetailDto;
import com.dcc.vm.dto.VmServiceDto;
import com.dcc.vm.service.VmServiceManager;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/vm")
public class VmController {

    private final VmServiceManager vmServiceManager;

    public VmController(VmServiceManager vmServiceManager) {
        this.vmServiceManager = vmServiceManager;
    }

    @GetMapping("/services")
    public ApiResponse<List<VmServiceDto>> listServices(
            @RequestParam(name = "envId", defaultValue = "local") String envId
    ) {
        return ApiResponse.ok(vmServiceManager.listServices(envId));
    }

    @GetMapping("/services/{unit}")
    public ApiResponse<VmServiceDetailDto> getServiceDetail(
            @PathVariable("unit") String unit,
            @RequestParam(name = "envId", defaultValue = "local") String envId
    ) {
        return ApiResponse.ok(vmServiceManager.getServiceDetail(envId, unit));
    }

    @GetMapping("/logs")
    public ApiResponse<VmLogsDto> getServiceLogs(
            @RequestParam("unit") String unit,
            @RequestParam(name = "tail", required = false) Integer tail,
            @RequestParam(name = "envId", defaultValue = "local") String envId
    ) {
        return ApiResponse.ok(vmServiceManager.getServiceLogs(envId, unit, tail));
    }

    @GetMapping(value = "/logs/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamServiceLogs(
            @RequestParam("unit") String unit,
            @RequestParam(name = "tail", defaultValue = "100") Integer tail,
            @RequestParam(name = "envId", defaultValue = "local") String envId
    ) {
        return vmServiceManager.streamServiceLogs(envId, unit, tail);
    }

    @PostMapping("/services/{unit}/restart")
    public ApiResponse<Map<String, Object>> restartService(
            @PathVariable("unit") String unit,
            @RequestParam(name = "envId", defaultValue = "local") String envId
    ) {
        return ApiResponse.ok(vmServiceManager.restartService(envId, unit));
    }

    @GetMapping("/files/logs")
    public ApiResponse<VmLogsDto> getFileLogs(
            @RequestParam("path") String path,
            @RequestParam(name = "tail", required = false) Integer tail,
            @RequestParam(name = "envId", defaultValue = "local") String envId
    ) {
        return ApiResponse.ok(vmServiceManager.getFileLogs(envId, path, tail));
    }

    @GetMapping(value = "/files/logs/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamFileLogs(
            @RequestParam("path") String path,
            @RequestParam(name = "tail", defaultValue = "100") Integer tail,
            @RequestParam(name = "envId", defaultValue = "local") String envId
    ) {
        return vmServiceManager.streamFileLogs(envId, path, tail);
    }
}
