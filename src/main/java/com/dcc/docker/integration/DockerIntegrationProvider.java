package com.dcc.docker.integration;

import com.dcc.docker.dto.DockerStatusDto;
import com.dcc.docker.service.DockerService;
import com.dcc.integration.dto.IntegrationStatusDto;
import com.dcc.integration.provider.IntegrationProvider;
import org.springframework.stereotype.Component;

@Component
public class DockerIntegrationProvider implements IntegrationProvider {

    private final DockerService dockerService;

    public DockerIntegrationProvider(DockerService dockerService) {
        this.dockerService = dockerService;
    }

    @Override
    public String id() {
        return "docker";
    }

    @Override
    public String name() {
        return "Docker Engine";
    }

    @Override
    public String category() {
        return "Container Runtime";
    }

    @Override
    public String phase() {
        return "Phase 2";
    }

    @Override
    public IntegrationStatusDto getStatus() {
        DockerStatusDto status = dockerService.getStatus();
        if (status.available()) {
            String version = status.engineVersion() != null ? "v" + status.engineVersion() : "connected";
            String description = String.format(
                    "Docker Engine %s (%d running containers, %d local images).",
                    version,
                    status.containersRunning(),
                    status.imagesCount()
            );
            return new IntegrationStatusDto(
                    id(),
                    name(),
                    category(),
                    "CONNECTED",
                    true,
                    phase(),
                    description
            );
        }
        String description = (status.message() != null && !status.message().isBlank())
                ? status.message()
                : "Docker Engine is not reachable. Start Docker Desktop or Docker Engine to enable container management.";
        return new IntegrationStatusDto(
                id(),
                name(),
                category(),
                "DISCONNECTED",
                false,
                phase(),
                description
        );
    }
}
