package com.dcc.logs.service;

import com.dcc.common.exception.DockerOperationException;
import com.dcc.common.exception.DockerUnavailableException;
import com.dcc.docker.cli.ProcessBuilderDockerCommandExecutor;
import com.dcc.docker.parser.DockerOutputParser;
import com.dcc.docker.provider.DockerProvider;
import com.dcc.docker.provider.DockerProviderResolver;
import org.springframework.beans.factory.annotation.Autowired;
import com.dcc.docker.validation.DockerInputValidator;
import com.dcc.logs.dto.ContainerLogsDto;
import com.dcc.logs.dto.LogLineDto;
import com.dcc.logs.dto.LogStreamStatusDto;
import com.dcc.settings.service.SettingsService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

@Service
public class ContainerLogService {

    private static final Logger log = LoggerFactory.getLogger(ContainerLogService.class);

    public static final int DEFAULT_STREAM_TAIL = 100;
    public static final int MAX_ACTIVE_STREAMS = 12;
    private static final long SSE_TIMEOUT_MS = 30L * 60L * 1000L; // 30 minutes
    private static final int MAX_LINE_LENGTH = 65_536;

    private final DockerProvider dockerProvider;
    private final DockerProviderResolver providerResolver;
    private final DockerOutputParser outputParser;
    private final DockerInputValidator validator;
    private final SettingsService settingsService;
    private final ThreadPoolExecutor streamExecutor;
    private final Set<Process> activeProcesses = ConcurrentHashMap.newKeySet();

    public ContainerLogService(
            DockerProvider dockerProvider,
            DockerOutputParser outputParser,
            DockerInputValidator validator,
            SettingsService settingsService
    ) {
        this(dockerProvider, null, outputParser, validator, settingsService);
    }

    @Autowired
    public ContainerLogService(
            DockerProvider dockerProvider,
            DockerProviderResolver providerResolver,
            DockerOutputParser outputParser,
            DockerInputValidator validator,
            SettingsService settingsService
    ) {
        this.dockerProvider = dockerProvider;
        this.providerResolver = providerResolver;
        this.outputParser = outputParser;
        this.validator = validator;
        this.settingsService = settingsService;
        AtomicInteger counter = new AtomicInteger(1);
        this.streamExecutor = new ThreadPoolExecutor(
                4,
                MAX_ACTIVE_STREAMS * 2,
                60L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(MAX_ACTIVE_STREAMS * 2),
                runnable -> {
                    Thread thread = new Thread(runnable, "docker-log-stream-" + counter.getAndIncrement());
                    thread.setDaemon(true);
                    return thread;
                },
                new ThreadPoolExecutor.AbortPolicy()
        );
    }

    public ContainerLogsDto getLogs(String containerId, Integer tail, boolean timestamps) {
        return getLogs(DockerProviderResolver.LOCAL_ENV_ID, containerId, tail, timestamps);
    }

    public ContainerLogsDto getLogs(String envId, String containerId, Integer tail, boolean timestamps) {
        String validId = validator.validateContainerId(containerId);
        int defaultTail = settingsService.getSettings() != null
                ? settingsService.getSettings().defaultLogTail()
                : 200;
        int effectiveTail = validator.resolveLogTail(tail, defaultTail);

        ContainerLogsDto result = provider(envId).getContainerLogs(validId, effectiveTail, timestamps);
        boolean cappedByRequest = tail != null && tail > DockerInputValidator.MAX_LOG_TAIL
                && result.lines().size() >= effectiveTail;
        if (cappedByRequest && !result.truncated()) {
            return new ContainerLogsDto(result.containerId(), result.tail(), true, result.lines());
        }
        return result;
    }

    public SseEmitter streamLogs(String containerId, Integer tail, boolean timestamps) {
        return streamLogs(DockerProviderResolver.LOCAL_ENV_ID, containerId, tail, timestamps);
    }

    public SseEmitter streamLogs(String envId, String containerId, Integer tail, boolean timestamps) {
        String validId = validator.validateContainerId(containerId);
        int effectiveTail = validator.resolveLogTail(tail, DEFAULT_STREAM_TAIL);

        if (activeProcesses.size() >= MAX_ACTIVE_STREAMS) {
            throw new DockerOperationException("Maximum concurrent log streams reached (" + MAX_ACTIVE_STREAMS + "). Close an existing stream first.");
        }

        Process process;
        try {
            process = provider(envId).startContainerLogStream(validId, effectiveTail, timestamps);
        } catch (IOException ex) {
            throw new DockerUnavailableException(
                    "Unable to start Docker log stream for container '" + validId + "': " + ex.getMessage()
            );
        }

        activeProcesses.add(process);
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        AtomicBoolean closed = new AtomicBoolean(false);
        Object sendLock = new Object();

        Runnable cleanup = () -> {
            if (closed.compareAndSet(false, true)) {
                activeProcesses.remove(process);
                ProcessBuilderDockerCommandExecutor.destroyProcessTree(process);
            }
        };

        emitter.onCompletion(cleanup);
        emitter.onTimeout(() -> {
            log.debug("SSE log stream timed out for container {}", validId);
            cleanup.run();
            completeQuietly(emitter);
        });
        emitter.onError(ex -> {
            log.debug("SSE log stream error for container {}: {}", validId, ex.getMessage());
            cleanup.run();
        });

        boolean initialSent = sendEvent(
                emitter,
                sendLock,
                "status",
                new LogStreamStatusDto(true, "Connected to live log stream for " + validId),
                closed,
                cleanup
        );
        if (!initialSent) {
            completeQuietly(emitter);
            return emitter;
        }

        AtomicInteger remainingReaders = new AtomicInteger(2);
        AtomicReference<String> lastStderrLine = new AtomicReference<>("");

        try {
            streamExecutor.execute(() -> pumpStream(
                    process.getInputStream(),
                    "stdout",
                    timestamps,
                    emitter,
                    sendLock,
                    closed,
                    cleanup,
                    remainingReaders,
                    process,
                    lastStderrLine
            ));
            streamExecutor.execute(() -> pumpStream(
                    process.getErrorStream(),
                    "stderr",
                    timestamps,
                    emitter,
                    sendLock,
                    closed,
                    cleanup,
                    remainingReaders,
                    process,
                    lastStderrLine
            ));
        } catch (RejectedExecutionException ex) {
            cleanup.run();
            completeQuietly(emitter);
            throw new DockerOperationException("Log streaming executor is saturated. Please retry shortly.");
        }

        return emitter;
    }

    private DockerProvider provider(String envId) {
        if (DockerProviderResolver.isLocal(envId) || providerResolver == null) {
            return dockerProvider;
        }
        return providerResolver.resolve(envId);
    }

    public int getActiveStreamCount() {
        return activeProcesses.size();
    }

    private void pumpStream(
            InputStream inputStream,
            String streamName,
            boolean timestamps,
            SseEmitter emitter,
            Object sendLock,
            AtomicBoolean closed,
            Runnable cleanup,
            AtomicInteger remainingReaders,
            Process process,
            AtomicReference<String> lastStderrLine
    ) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream, StandardCharsets.UTF_8))) {
            String rawLine;
            while (!closed.get() && (rawLine = reader.readLine()) != null) {
                String safeLine = rawLine.length() > MAX_LINE_LENGTH
                        ? rawLine.substring(0, MAX_LINE_LENGTH) + "... [truncated]"
                        : rawLine;
                if ("stderr".equals(streamName) && !safeLine.isBlank()) {
                    lastStderrLine.set(safeLine.trim());
                }
                LogLineDto logLine = outputParser.parseLogLine(safeLine, streamName, timestamps);
                if (!sendEvent(emitter, sendLock, "log", logLine, closed, cleanup)) {
                    break;
                }
            }
        } catch (IOException ex) {
            if (!closed.get()) {
                log.debug("Docker log {} reader ended: {}", streamName, ex.getMessage());
            }
        } finally {
            if (remainingReaders.decrementAndGet() == 0) {
                finishStream(process, emitter, sendLock, closed, cleanup, lastStderrLine.get());
            }
        }
    }

    private void finishStream(
            Process process,
            SseEmitter emitter,
            Object sendLock,
            AtomicBoolean closed,
            Runnable cleanup,
            String lastStderr
    ) {
        try {
            if (!closed.get()) {
                String message = "Log stream ended";
                try {
                    if (process.waitFor(2, TimeUnit.SECONDS)) {
                        int exitCode = process.exitValue();
                        if (exitCode != 0 && lastStderr != null && !lastStderr.isBlank()) {
                            message = "Log stream disconnected: " + lastStderr;
                        } else if (exitCode != 0) {
                            message = "Log stream disconnected (exit code " + exitCode + ")";
                        }
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
                sendEvent(emitter, sendLock, "status", new LogStreamStatusDto(false, message), closed, cleanup);
                completeQuietly(emitter);
            }
        } finally {
            cleanup.run();
        }
    }

    private boolean sendEvent(
            SseEmitter emitter,
            Object sendLock,
            String eventName,
            Object data,
            AtomicBoolean closed,
            Runnable cleanup
    ) {
        if (closed.get()) {
            return false;
        }
        synchronized (sendLock) {
            if (closed.get()) {
                return false;
            }
            try {
                emitter.send(SseEmitter.event().name(eventName).data(data));
                return true;
            } catch (IOException | IllegalStateException ex) {
                log.debug("SSE client disconnected during '{}' event: {}", eventName, ex.getMessage());
                cleanup.run();
                return false;
            }
        }
    }

    private void completeQuietly(SseEmitter emitter) {
        try {
            emitter.complete();
        } catch (Exception ignored) {
            // Already completed or disconnected
        }
    }

    @PreDestroy
    public void shutdown() {
        for (Process process : activeProcesses) {
            ProcessBuilderDockerCommandExecutor.destroyProcessTree(process);
        }
        activeProcesses.clear();
        streamExecutor.shutdownNow();
    }
}
