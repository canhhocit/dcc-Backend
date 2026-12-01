package com.dcc.docker.cli;

import com.dcc.common.exception.DockerUnavailableException;
import com.dcc.common.exception.ValidationException;
import com.dcc.docker.validation.DockerInputValidator;
import com.dcc.settings.dto.AppSettingsDto;
import com.dcc.settings.service.SettingsService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ProcessBuilderDockerCommandExecutorTest {

    @Mock
    private SettingsService settingsService;

    private ProcessBuilderDockerCommandExecutor executor;

    @BeforeEach
    void setUp() {
        executor = new ProcessBuilderDockerCommandExecutor(settingsService, new DockerInputValidator());
    }

    @AfterEach
    void tearDown() {
        executor.shutdown();
    }

    @Test
    void rejectsDisallowedSubcommandBeforeStartingProcess() {
        assertThatThrownBy(() -> executor.execute("exec", List.of("-it", "web", "sh"), Duration.ofSeconds(5)))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("not allowed");
    }

    @Test
    void rejectsMaliciousCliPathConfiguration() {
        when(settingsService.getSettings()).thenReturn(
                new AppSettingsDto(2, 60, 200, 15, "docker; calc.exe", "dark")
        );

        assertThatThrownBy(() -> executor.execute("ps", List.of(), Duration.ofSeconds(5)))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("Invalid Docker CLI path");
    }

    @Test
    void throwsDockerUnavailableWhenBinaryCannotBeExecuted() {
        when(settingsService.getSettings()).thenReturn(
                new AppSettingsDto(2, 60, 200, 15, "definitely-nonexistent-docker-binary-xyz", "dark")
        );

        assertThatThrownBy(() -> executor.execute("info", List.of("--format", "{{json .}}"), Duration.ofSeconds(5)))
                .isInstanceOf(DockerUnavailableException.class)
                .hasMessageContaining("Docker CLI could not be executed");
    }
}
