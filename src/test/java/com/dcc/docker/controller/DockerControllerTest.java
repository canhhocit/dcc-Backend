package com.dcc.docker.controller;

import com.dcc.common.config.WebConfig;
import com.dcc.common.exception.DockerUnavailableException;
import com.dcc.common.exception.GlobalExceptionHandler;
import com.dcc.common.exception.ValidationException;
import com.dcc.docker.dto.ContainerActionResultDto;
import com.dcc.docker.dto.ContainerDetailDto;
import com.dcc.docker.dto.ContainerMountDto;
import com.dcc.docker.dto.ContainerPortDto;
import com.dcc.docker.dto.ContainerStatsDto;
import com.dcc.docker.dto.ContainerSummaryDto;
import com.dcc.docker.dto.DockerImageDto;
import com.dcc.docker.dto.DockerStatusDto;
import com.dcc.docker.dto.ImagePullRequest;
import com.dcc.docker.dto.ImagePullResultDto;
import com.dcc.docker.dto.ImageRemoveResultDto;
import com.dcc.docker.service.DockerService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(DockerController.class)
@Import({GlobalExceptionHandler.class, WebConfig.class})
class DockerControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private DockerService dockerService;

    @Test
    void getStatusReturnsHttp200EvenWhenDockerIsOffline() throws Exception {
        when(dockerService.getStatus("local")).thenReturn(DockerStatusDto.unavailable("Docker Desktop is not running"));

        mockMvc.perform(get("/api/v1/docker/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.available").value(false))
                .andExpect(jsonPath("$.data.message").value("Docker Desktop is not running"));
    }

    @Test
    void listContainersReturns503WhenDockerUnavailable() throws Exception {
        when(dockerService.listContainers("local", true))
                .thenThrow(new DockerUnavailableException("Docker Engine is unavailable"));

        mockMvc.perform(get("/api/v1/docker/containers").param("all", "true"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error.code").value("DOCKER_UNAVAILABLE"));
    }

    @Test
    void listContainersReturnsSummaries() throws Exception {
        when(dockerService.listContainers("local", true)).thenReturn(List.of(
                new ContainerSummaryDto(
                        "abcdef1234567890",
                        "abcdef123456",
                        "web-nginx",
                        "nginx:alpine",
                        "running",
                        "Up 10 minutes",
                        "2026-12-01T07:00:00Z",
                        List.of("0.0.0.0:8080->80/tcp")
                )
        ));

        mockMvc.perform(get("/api/v1/docker/containers"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data[0].shortId").value("abcdef123456"))
                .andExpect(jsonPath("$.data[0].name").value("web-nginx"));
    }

    @Test
    void getContainerDetailRejectsSemicolonInjectionWithHttp400() throws Exception {
        mockMvc.perform(get("/api/v1/docker/containers/invalid;rm"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
    }

    @Test
    void getContainerDetailReturnsEnvKeysOnly() throws Exception {
        when(dockerService.getContainerDetail("local", "web-nginx")).thenReturn(new ContainerDetailDto(
                "abcdef1234567890",
                "abcdef123456",
                "web-nginx",
                "nginx:alpine",
                "running",
                "running",
                "2026-12-01T07:00:00Z",
                "2026-12-01T07:00:02Z",
                0,
                "linux",
                "nginx -g daemon off;",
                List.of("NGINX_PORT", "SECRET_KEY"),
                List.of(new ContainerMountDto("bind", "/host", "/app", true)),
                List.of(new ContainerPortDto("80", "127.0.0.1", "8080", "tcp")),
                List.of("bridge"),
                Map.of("env", "dev")
        ));

        mockMvc.perform(get("/api/v1/docker/containers/web-nginx"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.envKeys[0]").value("NGINX_PORT"))
                .andExpect(jsonPath("$.data.envKeys[1]").value("SECRET_KEY"))
                .andExpect(jsonPath("$.data.mounts[0].destination").value("/app"))
                .andExpect(jsonPath("$.data.ports[0].hostPort").value("8080"));
    }

    @Test
    void containerLifecycleEndpointsWork() throws Exception {
        when(dockerService.startContainer("local", "web-1"))
                .thenReturn(new ContainerActionResultDto("web-1", "START", true, "Container started successfully"));
        when(dockerService.stopContainer("local", "web-1"))
                .thenReturn(new ContainerActionResultDto("web-1", "STOP", true, "Container stopped successfully"));
        when(dockerService.restartContainer("local", "web-1"))
                .thenReturn(new ContainerActionResultDto("web-1", "RESTART", true, "Container restarted successfully"));

        mockMvc.perform(post("/api/v1/docker/containers/web-1/start"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.action").value("START"))
                .andExpect(jsonPath("$.data.success").value(true));

        mockMvc.perform(post("/api/v1/docker/containers/web-1/stop"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.action").value("STOP"));

        mockMvc.perform(post("/api/v1/docker/containers/web-1/restart"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.action").value("RESTART"));
    }

    @Test
    void containerStatsEndpointsRouteCorrectly() throws Exception {
        ContainerStatsDto stats = new ContainerStatsDto(
                "abcdef123456", "web-1", 1.5, 52_428_800L, 1_073_741_824L, 4.88, 1024L, 2048L, 0L, 0L, 8
        );
        when(dockerService.getAllContainerStats("local")).thenReturn(List.of(stats));
        when(dockerService.getContainerStats("local", "abcdef123456")).thenReturn(stats);

        mockMvc.perform(get("/api/v1/docker/containers/stats"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].containerId").value("abcdef123456"))
                .andExpect(jsonPath("$.data[0].cpuPercent").value(1.5));

        mockMvc.perform(get("/api/v1/docker/containers/abcdef123456/stats"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("web-1"))
                .andExpect(jsonPath("$.data.pids").value(8));
    }

    @Test
    void imageEndpointsWorkAndValidatePullReference() throws Exception {
        when(dockerService.listImages("local")).thenReturn(List.of(
                new DockerImageDto("sha256:0123456789abcdef", "0123456789ab", "nginx", "alpine", 43_000_000L, "2026-12-01")
        ));
        when(dockerService.pullImage("local", new ImagePullRequest("nginx:alpine")))
                .thenReturn(new ImagePullResultDto("nginx:alpine", "Image is up to date", List.of("Image is up to date")));
        when(dockerService.removeImage("local", "0123456789ab", true))
                .thenReturn(new ImageRemoveResultDto("0123456789ab", true, "Image removed successfully"));

        mockMvc.perform(get("/api/v1/docker/images"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].repository").value("nginx"));

        mockMvc.perform(post("/api/v1/docker/images/pull")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new ImagePullRequest("nginx:alpine"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reference").value("nginx:alpine"));

        mockMvc.perform(delete("/api/v1/docker/images/0123456789ab").param("force", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.removed").value(true));

        when(dockerService.pullImage(eq("local"), any(ImagePullRequest.class)))
                .thenThrow(new ValidationException("Invalid image reference format"));

        mockMvc.perform(post("/api/v1/docker/images/pull")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reference\":\"--bad;rm\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
    }
}
