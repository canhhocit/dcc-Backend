package com.dcc.docker.provider;

import com.dcc.common.exception.DockerOperationException;
import com.dcc.common.exception.DockerUnavailableException;
import com.dcc.common.exception.ResourceNotFoundException;
import com.dcc.docker.cli.DockerCommandExecutor;
import com.dcc.docker.cli.DockerCommandResult;
import com.dcc.docker.dto.DockerStatusDto;
import com.dcc.docker.parser.DockerOutputParser;
import com.dcc.docker.validation.DockerInputValidator;
import com.dcc.logs.dto.ContainerLogsDto;
import com.dcc.settings.dto.AppSettingsDto;
import com.dcc.settings.service.SettingsService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class LocalDockerCliProviderTest {

    @Mock
    private DockerCommandExecutor commandExecutor;

    @Mock
    private SettingsService settingsService;

    private LocalDockerCliProvider provider;

    @BeforeEach
    void setUp() {
        provider = new LocalDockerCliProvider(
                commandExecutor,
                new DockerOutputParser(new ObjectMapper()),
                new DockerInputValidator(),
                settingsService
        );
        when(settingsService.getSettings()).thenReturn(AppSettingsDto.defaults());
    }

    @Test
    void getStatusReturnsUnavailableGracefullyWhenDaemonIsStopped() {
        when(commandExecutor.execute(eq("info"), eq(List.of("--format", "{{json .}}")), any(Duration.class)))
                .thenReturn(new DockerCommandResult(
                        1,
                        "",
                        "error during connect: open //./pipe/dockerDesktopLinuxEngine: The system cannot find the file specified.",
                        false,
                        false
                ));

        DockerStatusDto status = provider.getStatus();

        assertThat(status.available()).isFalse();
        assertThat(status.engineVersion()).isNull();
        assertThat(status.message()).contains("error during connect");
    }

    @Test
    void getStatusReturnsUnavailableGracefullyWhenCliMissing() {
        when(commandExecutor.execute(eq("info"), eq(List.of("--format", "{{json .}}")), any(Duration.class)))
                .thenThrow(new DockerUnavailableException("Docker CLI could not be executed"));

        DockerStatusDto status = provider.getStatus();

        assertThat(status.available()).isFalse();
        assertThat(status.message()).contains("Docker CLI");
    }

    @Test
    void listContainersThrowsDockerUnavailableWhenDaemonDisconnected() {
        when(commandExecutor.execute(eq("ps"), eq(List.of("-a", "--no-trunc", "--format", "{{json .}}")), any(Duration.class)))
                .thenReturn(new DockerCommandResult(
                        1,
                        "",
                        "Cannot connect to the Docker daemon at unix:///var/run/docker.sock. Is the docker daemon running?",
                        false,
                        false
                ));

        assertThatThrownBy(() -> provider.listContainers(true))
                .isInstanceOf(DockerUnavailableException.class)
                .hasMessageContaining("Docker Engine is unavailable");
    }

    @Test
    void inspectContainerThrowsResourceNotFoundWhenContainerMissing() {
        when(commandExecutor.execute(eq("inspect"), eq(List.of("--type=container", "missing-box")), any(Duration.class)))
                .thenReturn(new DockerCommandResult(
                        1,
                        "",
                        "Error response from daemon: No such container: missing-box",
                        false,
                        false
                ));

        assertThatThrownBy(() -> provider.inspectContainer("missing-box"))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("No such container");
    }

    @Test
    void startContainerThrowsOperationExceptionOnTimeout() {
        when(commandExecutor.execute(eq("start"), eq(List.of("web-1")), eq(Duration.ofSeconds(15))))
                .thenReturn(new DockerCommandResult(-1, "", "", true, false));

        assertThatThrownBy(() -> provider.startContainer("web-1"))
                .isInstanceOf(DockerOperationException.class)
                .hasMessageContaining("timed out");
    }

    @Test
    void removeImagePassesForceFlagWhenRequested() {
        when(commandExecutor.execute(eq("rmi"), eq(List.of("-f", "nginx:alpine")), any(Duration.class)))
                .thenReturn(new DockerCommandResult(0, "Untagged: nginx:alpine\n", "", false, false));

        var result = provider.removeImage("nginx:alpine", true);

        assertThat(result.removed()).isTrue();
        assertThat(result.imageId()).isEqualTo("nginx:alpine");
        verify(commandExecutor).execute(eq("rmi"), eq(List.of("-f", "nginx:alpine")), eq(Duration.ofSeconds(15)));
    }

    @Test
    void getContainerLogsMergesStdoutAndStderrChronologicallyAndRespectsBounds() {
        String stdout = "2026-12-01T07:00:01Z Starting service\n2026-12-01T07:00:03Z Listening on 8080\n";
        String stderr = "2026-12-01T07:00:02Z Warning: cache cold\n";

        when(commandExecutor.execute(
                eq("logs"),
                eq(List.of("--tail", "2", "--timestamps", "web-1")),
                any(Duration.class)
        )).thenReturn(new DockerCommandResult(0, stdout, stderr, false, false));

        ContainerLogsDto logs = provider.getContainerLogs("web-1", 2, true);

        assertThat(logs.containerId()).isEqualTo("web-1");
        assertThat(logs.tail()).isEqualTo(2);
        assertThat(logs.truncated()).isTrue();
        assertThat(logs.lines()).hasSize(2);
        assertThat(logs.lines().get(0).stream()).isEqualTo("stderr");
        assertThat(logs.lines().get(0).message()).isEqualTo("Warning: cache cold");
        assertThat(logs.lines().get(1).stream()).isEqualTo("stdout");
        assertThat(logs.lines().get(1).message()).isEqualTo("Listening on 8080");
    }
}
