package com.dcc.logs.controller;

import com.dcc.common.api.ApiResponse;
import com.dcc.logs.dto.ContainerLogsDto;
import com.dcc.logs.service.ContainerLogService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/v1/logs")
public class LogsController {

    private final ContainerLogService containerLogService;

    public LogsController(ContainerLogService containerLogService) {
        this.containerLogService = containerLogService;
    }

    @GetMapping("/containers/{id}")
    public ApiResponse<ContainerLogsDto> getContainerLogs(
            @PathVariable("id") String id,
            @RequestParam(name = "tail", required = false) Integer tail,
            @RequestParam(name = "timestamps", defaultValue = "true") boolean timestamps,
            @RequestParam(name = "envId", defaultValue = "local") String envId
    ) {
        return ApiResponse.ok(containerLogService.getLogs(envId, id, tail, timestamps));
    }

    @GetMapping(value = "/containers/{id}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamContainerLogs(
            @PathVariable("id") String id,
            @RequestParam(name = "tail", defaultValue = "100") Integer tail,
            @RequestParam(name = "timestamps", defaultValue = "true") boolean timestamps,
            @RequestParam(name = "envId", defaultValue = "local") String envId
    ) {
        return containerLogService.streamLogs(envId, id, tail, timestamps);
    }
}
