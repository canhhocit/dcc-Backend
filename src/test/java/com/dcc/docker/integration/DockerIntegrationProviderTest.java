package com.dcc.docker.integration;

import com.dcc.docker.dto.DockerStatusDto;
import com.dcc.docker.service.DockerService;
import com.dcc.integration.dto.IntegrationStatusDto;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DockerIntegrationProviderTest {

    @Mock
    private DockerService dockerService;

    @Test
    void reportsConnectedWhenDockerEngineIsAvailable() {
        when(dockerService.getStatus()).thenReturn(new DockerStatusDto(
                true, "27.3.1", "1.47", "Docker Desktop", "x86_64", 4, 0, 1, 9, "Running"
        ));

        DockerIntegrationProvider provider = new DockerIntegrationProvider(dockerService);
        IntegrationStatusDto status = provider.getStatus();

        assertThat(status.id()).isEqualTo("docker");
        assertThat(status.name()).isEqualTo("Docker Engine");
        assertThat(status.available()).isTrue();
        assertThat(status.status()).isEqualTo("CONNECTED");
        assertThat(status.phase()).isEqualTo("Phase 2");
        assertThat(status.description()).contains("v27.3.1").contains("4 running");
    }

    @Test
    void reportsDisconnectedWhenDockerEngineIsUnavailable() {
        when(dockerService.getStatus()).thenReturn(DockerStatusDto.unavailable("Docker Desktop is stopped."));

        DockerIntegrationProvider provider = new DockerIntegrationProvider(dockerService);
        IntegrationStatusDto status = provider.getStatus();

        assertThat(status.available()).isFalse();
        assertThat(status.status()).isEqualTo("DISCONNECTED");
        assertThat(status.description()).isEqualTo("Docker Desktop is stopped.");
    }
}
