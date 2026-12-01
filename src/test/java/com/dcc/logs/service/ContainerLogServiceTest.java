package com.dcc.logs.service;

import com.dcc.common.exception.DockerUnavailableException;
import com.dcc.common.exception.ValidationException;
import com.dcc.docker.parser.DockerOutputParser;
import com.dcc.docker.provider.DockerProvider;
import com.dcc.docker.validation.DockerInputValidator;
import com.dcc.logs.dto.ContainerLogsDto;
import com.dcc.logs.dto.LogLineDto;
import com.dcc.settings.dto.AppSettingsDto;
import com.dcc.settings.service.SettingsService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ContainerLogServiceTest {

    @Mock
    private DockerProvider dockerProvider;

    @Mock
    private SettingsService settingsService;

    private ContainerLogService logService;

    @BeforeEach
    void setUp() {
        logService = new ContainerLogService(
                dockerProvider,
                new DockerOutputParser(new ObjectMapper()),
                new DockerInputValidator(),
                settingsService
        );
    }

    @AfterEach
    void tearDown() {
        logService.shutdown();
    }

    @Test
    void getLogsUsesSettingsDefaultTailAndCapsMaximumTail() {
        when(settingsService.getSettings()).thenReturn(AppSettingsDto.defaults());
        when(dockerProvider.getContainerLogs("web-1", 200, true))
                .thenReturn(new ContainerLogsDto("web-1", 200, false, List.of(
                        new LogLineDto("2026-12-01T07:00:00Z", "stdout", "ready")
                )));

        ContainerLogsDto defaultLogs = logService.getLogs("web-1", null, true);
        assertThat(defaultLogs.tail()).isEqualTo(200);
        assertThat(defaultLogs.lines()).hasSize(1);

        when(dockerProvider.getContainerLogs("web-1", DockerInputValidator.MAX_LOG_TAIL, true))
                .thenReturn(new ContainerLogsDto("web-1", DockerInputValidator.MAX_LOG_TAIL, false, List.of()));

        ContainerLogsDto cappedLogs = logService.getLogs("web-1", 99999, true);
        assertThat(cappedLogs.tail()).isEqualTo(DockerInputValidator.MAX_LOG_TAIL);
        verify(dockerProvider).getContainerLogs("web-1", DockerInputValidator.MAX_LOG_TAIL, true);
    }

    @Test
    void getLogsRejectsInvalidContainerIdAndNonPositiveTail() {
        assertThatThrownBy(() -> logService.getLogs("bad;id", 50, true))
                .isInstanceOf(ValidationException.class);

        when(settingsService.getSettings()).thenReturn(AppSettingsDto.defaults());
        assertThatThrownBy(() -> logService.getLogs("web-1", 0, true))
                .isInstanceOf(ValidationException.class);
    }

    @Test
    void streamLogsCleansUpProcessAfterNaturalCompletion() throws Exception {
        Process mockProcess = mock(Process.class);
        when(mockProcess.getInputStream()).thenReturn(
                new ByteArrayInputStream("2026-12-01T07:00:01Z hello\n".getBytes(StandardCharsets.UTF_8))
        );
        when(mockProcess.getErrorStream()).thenReturn(
                new ByteArrayInputStream("2026-12-01T07:00:02Z warn\n".getBytes(StandardCharsets.UTF_8))
        );
        when(mockProcess.descendants()).thenReturn(Stream.empty());
        when(mockProcess.waitFor(2, TimeUnit.SECONDS)).thenReturn(true);
        when(mockProcess.exitValue()).thenReturn(0);

        when(dockerProvider.startContainerLogStream("web-1", 100, true)).thenReturn(mockProcess);

        SseEmitter emitter = logService.streamLogs("web-1", 100, true);
        assertThat(emitter).isNotNull();

        long deadline = System.currentTimeMillis() + 3000;
        while (logService.getActiveStreamCount() > 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(25);
        }

        assertThat(logService.getActiveStreamCount()).isZero();
        verify(mockProcess, atLeastOnce()).destroyForcibly();
    }

    @Test
    void streamLogsDestroysSubprocessImmediatelyWhenShutdownCalled() throws Exception {
        PipedOutputStream outPipe = new PipedOutputStream();
        PipedInputStream stdout = new PipedInputStream(outPipe);
        PipedOutputStream errPipe = new PipedOutputStream();
        PipedInputStream stderr = new PipedInputStream(errPipe);

        Process mockProcess = mock(Process.class);
        lenient().when(mockProcess.getInputStream()).thenReturn(stdout);
        lenient().when(mockProcess.getErrorStream()).thenReturn(stderr);
        lenient().when(mockProcess.descendants()).thenReturn(Stream.empty());
        when(mockProcess.destroyForcibly()).thenAnswer(invocation -> {
            outPipe.close();
            errPipe.close();
            return mockProcess;
        });

        when(dockerProvider.startContainerLogStream("web-1", 50, true)).thenReturn(mockProcess);

        logService.streamLogs("web-1", 50, true);
        assertThat(logService.getActiveStreamCount()).isEqualTo(1);

        logService.shutdown();

        assertThat(logService.getActiveStreamCount()).isZero();
        verify(mockProcess, atLeastOnce()).destroyForcibly();
    }

    @Test
    void streamLogsThrowsDockerUnavailableWhenProcessFailsToStart() throws Exception {
        when(dockerProvider.startContainerLogStream(anyString(), anyInt(), anyBoolean()))
                .thenThrow(new IOException("Cannot run program docker"));

        assertThatThrownBy(() -> logService.streamLogs("web-1", 100, true))
                .isInstanceOf(DockerUnavailableException.class)
                .hasMessageContaining("Unable to start Docker log stream");
    }
}
