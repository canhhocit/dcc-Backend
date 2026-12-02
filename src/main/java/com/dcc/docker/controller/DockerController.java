package com.dcc.docker.controller;

import com.dcc.common.api.ApiResponse;
import com.dcc.docker.dto.ContainerActionResultDto;
import com.dcc.docker.dto.ContainerDetailDto;
import com.dcc.docker.dto.ContainerStatsDto;
import com.dcc.docker.dto.ContainerSummaryDto;
import com.dcc.docker.dto.DockerHubImageDto;
import com.dcc.docker.dto.DockerImageDto;
import com.dcc.docker.dto.DockerStatusDto;
import com.dcc.docker.dto.DockerVolumeDto;
import com.dcc.docker.dto.ImagePullRequest;
import com.dcc.docker.dto.ImagePullResultDto;
import com.dcc.docker.dto.ImageRemoveResultDto;
import com.dcc.docker.service.DockerService;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/docker")
public class DockerController {

    private final DockerService dockerService;

    public DockerController(DockerService dockerService) {
        this.dockerService = dockerService;
    }

    @GetMapping("/status")
    public ApiResponse<DockerStatusDto> getStatus(@RequestParam(name = "envId", defaultValue = "local") String envId) {
        return ApiResponse.ok(dockerService.getStatus(envId));
    }

    @GetMapping("/containers")
    public ApiResponse<List<ContainerSummaryDto>> listContainers(
            @RequestParam(name = "all", defaultValue = "true") boolean all,
            @RequestParam(name = "envId", defaultValue = "local") String envId
    ) {
        return ApiResponse.ok(dockerService.listContainers(envId, all));
    }

    @GetMapping("/containers/stats")
    public ApiResponse<List<ContainerStatsDto>> getAllContainerStats(@RequestParam(name = "envId", defaultValue = "local") String envId) {
        return ApiResponse.ok(dockerService.getAllContainerStats(envId));
    }

    @GetMapping("/containers/{id}")
    public ApiResponse<ContainerDetailDto> getContainerDetail(@PathVariable("id") String id, @RequestParam(name = "envId", defaultValue = "local") String envId) {
        return ApiResponse.ok(dockerService.getContainerDetail(envId, id));
    }

    @PostMapping("/containers/{id}/start")
    public ApiResponse<ContainerActionResultDto> startContainer(@PathVariable("id") String id, @RequestParam(name = "envId", defaultValue = "local") String envId) {
        return ApiResponse.ok(dockerService.startContainer(envId, id));
    }

    @PostMapping("/containers/{id}/stop")
    public ApiResponse<ContainerActionResultDto> stopContainer(@PathVariable("id") String id, @RequestParam(name = "envId", defaultValue = "local") String envId) {
        return ApiResponse.ok(dockerService.stopContainer(envId, id));
    }

    @PostMapping("/containers/{id}/restart")
    public ApiResponse<ContainerActionResultDto> restartContainer(@PathVariable("id") String id, @RequestParam(name = "envId", defaultValue = "local") String envId) {
        return ApiResponse.ok(dockerService.restartContainer(envId, id));
    }

    @GetMapping("/containers/{id}/stats")
    public ApiResponse<ContainerStatsDto> getContainerStats(@PathVariable("id") String id, @RequestParam(name = "envId", defaultValue = "local") String envId) {
        return ApiResponse.ok(dockerService.getContainerStats(envId, id));
    }

    @GetMapping("/images")
    public ApiResponse<List<DockerImageDto>> listImages(@RequestParam(name = "envId", defaultValue = "local") String envId) {
        return ApiResponse.ok(dockerService.listImages(envId));
    }

    @PostMapping("/images/pull")
    public ApiResponse<ImagePullResultDto> pullImage(@RequestBody ImagePullRequest request, @RequestParam(name = "envId", defaultValue = "local") String envId) {
        return ApiResponse.ok(dockerService.pullImage(envId, request));
    }

    @DeleteMapping("/images/{id}")
    public ApiResponse<ImageRemoveResultDto> removeImage(
            @PathVariable("id") String id,
            @RequestParam(name = "force", defaultValue = "false") boolean force,
            @RequestParam(name = "envId", defaultValue = "local") String envId
    ) {
        return ApiResponse.ok(dockerService.removeImage(envId, id, force));
    }

    @GetMapping("/volumes")
    public ApiResponse<List<DockerVolumeDto>> listVolumes(
            @RequestParam(name = "envId", defaultValue = "local") String envId
    ) {
        return ApiResponse.ok(dockerService.listVolumes(envId));
    }

    @DeleteMapping("/volumes/{name}")
    public ApiResponse<java.util.Map<String, Object>> removeVolume(
            @PathVariable("name") String name,
            @RequestParam(name = "envId", defaultValue = "local") String envId
    ) {
        return ApiResponse.ok(dockerService.removeVolume(envId, name));
    }

    @GetMapping("/hub/search")
    public ApiResponse<List<DockerHubImageDto>> searchHubImages(
            @RequestParam(name = "q") String query,
            @RequestParam(name = "envId", defaultValue = "local") String envId
    ) {
        return ApiResponse.ok(dockerService.searchHubImages(envId, query));
    }
}
