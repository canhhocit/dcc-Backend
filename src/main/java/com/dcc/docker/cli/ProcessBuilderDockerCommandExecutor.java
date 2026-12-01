package com.dcc.docker.cli;

import com.dcc.common.exception.DockerUnavailableException;
import com.dcc.docker.validation.DockerInputValidator;
import com.dcc.settings.service.SettingsService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

@Component
public class ProcessBuilderDockerCommandExecutor implements DockerCommandExecutor {

    private static final Logger log = LoggerFactory.getLogger(ProcessBuilderDockerCommandExecutor.class);
    private static final int READ_BUFFER_SIZE = 8192;

    private final SettingsService settingsService;
    private final DockerInputValidator validator;
    private final ExecutorService streamReaderPool;

    public ProcessBuilderDockerCommandExecutor(SettingsService settingsService, DockerInputValidator validator) {
        this.settingsService = settingsService;
        this.validator = validator;
        AtomicInteger threadCounter = new AtomicInteger(1);
        this.streamReaderPool = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "docker-cli-io-" + threadCounter.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        });
    }

    @Override
    public DockerCommandResult execute(String subcommand, List<String> args, Duration timeout, int maxOutputBytes) {
        List<String> command = buildValidatedCommand(subcommand, args);
        int boundedCap = Math.max(1024, maxOutputBytes);
        Duration effectiveTimeout = (timeout == null || timeout.isNegative() || timeout.isZero())
                ? Duration.ofSeconds(15)
                : timeout;

        Process process = startProcess(command);
        Future<ReadResult> stdoutFuture = streamReaderPool.submit(() -> readBounded(process.getInputStream(), boundedCap));
        Future<ReadResult> stderrFuture = streamReaderPool.submit(() -> readBounded(process.getErrorStream(), boundedCap));

        boolean finished;
        try {
            finished = process.waitFor(effectiveTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            destroyProcessTree(process);
            cancelFuture(stdoutFuture);
            cancelFuture(stderrFuture);
            return new DockerCommandResult(-1, "", "Command execution interrupted", true, false);
        }

        if (!finished) {
            log.warn("Docker command timed out after {}s: {} {}", effectiveTimeout.toSeconds(), command.get(0), subcommand);
            destroyProcessTree(process);
            ReadResult partialOut = collectQuietly(stdoutFuture);
            ReadResult partialErr = collectQuietly(stderrFuture);
            return new DockerCommandResult(
                    -1,
                    partialOut.content(),
                    partialErr.content(),
                    true,
                    partialOut.truncated() || partialErr.truncated()
            );
        }

        ReadResult stdout = collectQuietly(stdoutFuture);
        ReadResult stderr = collectQuietly(stderrFuture);
        return new DockerCommandResult(
                process.exitValue(),
                stdout.content(),
                stderr.content(),
                false,
                stdout.truncated() || stderr.truncated()
        );
    }

    @Override
    public Process startStreamingProcess(String subcommand, List<String> args) throws IOException {
        List<String> command = buildValidatedCommand(subcommand, args);
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.redirectErrorStream(false);
        return pb.start();
    }

    private List<String> buildValidatedCommand(String subcommand, List<String> args) {
        String safeSubcommand = validator.validateSubcommand(subcommand);
        String configuredCliPath = settingsService.getSettings() != null
                ? settingsService.getSettings().dockerCliPath()
                : "docker";
        String safeCliPath = validator.validateDockerCliPath(configuredCliPath);

        List<String> command = new ArrayList<>(2 + (args != null ? args.size() : 0));
        command.add(safeCliPath);
        command.add(safeSubcommand);
        if (args != null) {
            command.addAll(args);
        }
        return command;
    }

    private Process startProcess(List<String> command) {
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.redirectErrorStream(false);
        try {
            return pb.start();
        } catch (IOException ex) {
            log.debug("Failed to start Docker CLI '{}': {}", command.get(0), ex.getMessage());
            throw new DockerUnavailableException(
                    "Docker CLI could not be executed ('" + command.get(0) + "'). Ensure Docker Desktop or Docker Engine is installed and available on PATH."
            );
        }
    }

    private ReadResult readBounded(InputStream inputStream, int maxBytes) {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(Math.min(maxBytes, 16384));
        byte[] chunk = new byte[READ_BUFFER_SIZE];
        int totalStored = 0;
        boolean truncated = false;

        try (InputStream in = inputStream) {
            int read;
            while ((read = in.read(chunk)) != -1) {
                if (totalStored < maxBytes) {
                    int toWrite = Math.min(read, maxBytes - totalStored);
                    buffer.write(chunk, 0, toWrite);
                    totalStored += toWrite;
                    if (toWrite < read) {
                        truncated = true;
                    }
                } else {
                    truncated = true;
                }
            }
        } catch (IOException ex) {
            log.debug("Stream read terminated: {}", ex.getMessage());
        }

        return new ReadResult(buffer.toString(StandardCharsets.UTF_8), truncated);
    }

    private ReadResult collectQuietly(Future<ReadResult> future) {
        try {
            return future.get(2, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            return new ReadResult("", false);
        } catch (ExecutionException | TimeoutException ex) {
            future.cancel(true);
            return new ReadResult("", false);
        }
    }

    private void cancelFuture(Future<?> future) {
        if (future != null) {
            future.cancel(true);
        }
    }

    public static void destroyProcessTree(Process process) {
        if (process == null) {
            return;
        }
        try {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
        } catch (Exception ignored) {
            // Best-effort cleanup of child processes
        }
        try {
            process.destroyForcibly();
        } catch (Exception ignored) {
            // Best-effort process termination
        }
    }

    @PreDestroy
    public void shutdown() {
        streamReaderPool.shutdownNow();
    }

    private record ReadResult(String content, boolean truncated) {
    }
}
