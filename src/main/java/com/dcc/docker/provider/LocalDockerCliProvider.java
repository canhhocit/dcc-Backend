package com.dcc.docker.provider;

import com.dcc.common.exception.DockerOperationException;
import com.dcc.common.exception.DockerUnavailableException;
import com.dcc.common.exception.ResourceNotFoundException;
import com.dcc.docker.cli.DockerCommandExecutor;
import com.dcc.docker.cli.DockerCommandResult;
import com.dcc.docker.dto.ContainerActionResultDto;
import com.dcc.docker.dto.ContainerDetailDto;
import com.dcc.docker.dto.ContainerStatsDto;
import com.dcc.docker.dto.ContainerSummaryDto;
import com.dcc.docker.dto.DockerHubImageDto;
import com.dcc.docker.dto.DockerImageDto;
import com.dcc.docker.dto.DockerStatusDto;
import com.dcc.docker.dto.DockerVolumeDto;
import com.dcc.docker.dto.ImagePullResultDto;
import com.dcc.docker.dto.ImageRemoveResultDto;
import com.dcc.docker.parser.DockerOutputParser;
import com.dcc.docker.validation.DockerInputValidator;
import com.dcc.logs.dto.ContainerLogsDto;
import com.dcc.logs.dto.LogLineDto;
import com.dcc.settings.service.SettingsService;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

@Component
public class LocalDockerCliProvider implements DockerProvider {

    private static final String JSON_FORMAT = "{{json .}}";
    private static final List<String> UNAVAILABLE_INDICATORS = List.of(
            "cannot connect to the docker daemon",
            "error during connect",
            "is the docker daemon running",
            "docker_engine",
            "dockerdesktoplinuxengine",
            "daemon is not running",
            "the system cannot find the file specified",
            "connection refused",
            "no such file or directory",
            "cannot find the pipe",
            "permission denied while trying to connect",
            "command not found"
    );

    private static final List<String> NOT_FOUND_INDICATORS = List.of(
            "no such container",
            "no such object",
            "no such image",
            "error: no such"
    );

    private final DockerCommandExecutor commandExecutor;
    private final DockerOutputParser outputParser;
    private final DockerInputValidator validator;
    private final SettingsService settingsService;

    public LocalDockerCliProvider(
            DockerCommandExecutor commandExecutor,
            DockerOutputParser outputParser,
            DockerInputValidator validator,
            SettingsService settingsService
    ) {
        this.commandExecutor = commandExecutor;
        this.outputParser = outputParser;
        this.validator = validator;
        this.settingsService = settingsService;
    }

    @Override
    public DockerStatusDto getStatus() {
        try {
            DockerCommandResult result = commandExecutor.execute(
                    "info",
                    List.of("--format", JSON_FORMAT),
                    commandTimeout()
            );
            if (result.timedOut()) {
                return DockerStatusDto.unavailable("Docker Engine status check timed out.");
            }
            if (!result.isSuccess()) {
                if (!result.stdout().isBlank()) {
                    DockerStatusDto parsed = outputParser.parseDockerInfo(result.stdout());
                    if (!parsed.available()) {
                        return parsed;
                    }
                }
                String detail = firstMeaningfulLine(result.stderr());
                if (detail.isBlank()) {
                    detail = "Docker Engine is not reachable. Ensure Docker Desktop or Docker Engine is running.";
                }
                return DockerStatusDto.unavailable(detail);
            }
            return outputParser.parseDockerInfo(result.stdout());
        } catch (DockerUnavailableException ex) {
            return DockerStatusDto.unavailable(ex.getMessage());
        }
    }

    @Override
    public List<ContainerSummaryDto> listContainers(boolean all) {
        List<String> args = new ArrayList<>();
        if (all) {
            args.add("-a");
        }
        args.add("--no-trunc");
        args.add("--format");
        args.add(JSON_FORMAT);

        DockerCommandResult result = executeOrThrow("ps", args, "list containers");
        return outputParser.parseContainerList(result.stdout());
    }

    @Override
    public ContainerDetailDto inspectContainer(String containerId) {
        String validId = validator.validateContainerId(containerId);
        DockerCommandResult result = executeOrThrow(
                "inspect",
                List.of("--type=container", validId),
                "inspect container '" + validId + "'"
        );
        return outputParser.parseContainerDetail(result.stdout());
    }

    @Override
    public ContainerActionResultDto startContainer(String containerId) {
        String validId = validator.validateContainerId(containerId);
        executeOrThrow("start", List.of(validId), "start container '" + validId + "'");
        return new ContainerActionResultDto(validId, "START", true, "Container started successfully");
    }

    @Override
    public ContainerActionResultDto stopContainer(String containerId) {
        String validId = validator.validateContainerId(containerId);
        executeOrThrow("stop", List.of(validId), "stop container '" + validId + "'");
        return new ContainerActionResultDto(validId, "STOP", true, "Container stopped successfully");
    }

    @Override
    public ContainerActionResultDto restartContainer(String containerId) {
        String validId = validator.validateContainerId(containerId);
        executeOrThrow("restart", List.of(validId), "restart container '" + validId + "'");
        return new ContainerActionResultDto(validId, "RESTART", true, "Container restarted successfully");
    }

    @Override
    public List<ContainerStatsDto> getAllContainerStats() {
        DockerCommandResult result = executeOrThrow(
                "stats",
                List.of("--no-stream", "--no-trunc", "--format", JSON_FORMAT),
                "fetch container stats"
        );
        return outputParser.parseContainerStats(result.stdout());
    }

    @Override
    public ContainerStatsDto getContainerStats(String containerId) {
        String validId = validator.validateContainerId(containerId);
        DockerCommandResult result = executeOrThrow(
                "stats",
                List.of("--no-stream", "--no-trunc", "--format", JSON_FORMAT, validId),
                "fetch stats for container '" + validId + "'"
        );
        List<ContainerStatsDto> stats = outputParser.parseContainerStats(result.stdout());
        if (stats.isEmpty()) {
            throw new ResourceNotFoundException("Stats not available for container: " + validId);
        }
        return stats.get(0);
    }

    @Override
    public List<DockerImageDto> listImages() {
        DockerCommandResult result = executeOrThrow(
                "images",
                List.of("--no-trunc", "--format", JSON_FORMAT),
                "list images"
        );
        return outputParser.parseImages(result.stdout());
    }

    @Override
    public ImagePullResultDto pullImage(String reference) {
        String validRef = validator.validateImageReference(reference);
        DockerCommandResult result = executeOrThrow(
                "pull",
                List.of(validRef),
                "pull image '" + validRef + "'"
        );
        List<String> outputLines = Arrays.stream(result.stdout().split("\\r?\\n"))
                .map(String::trim)
                .filter(line -> !line.isEmpty())
                .toList();
        String status = outputLines.isEmpty()
                ? "Image pulled successfully"
                : outputLines.get(outputLines.size() - 1);
        return new ImagePullResultDto(validRef, status, outputLines);
    }

    @Override
    public ImageRemoveResultDto removeImage(String imageId, boolean force) {
        String validId = validator.validateImageId(imageId);
        List<String> args = new ArrayList<>();
        if (force) {
            args.add("-f");
        }
        args.add(validId);

        executeOrThrow("rmi", args, "remove image '" + validId + "'");
        return new ImageRemoveResultDto(validId, true, "Image removed successfully");
    }

    @Override
    public List<DockerVolumeDto> listVolumes() {
        DockerCommandResult result = executeOrThrow(
                "volume",
                List.of("ls", "--format", JSON_FORMAT),
                "list volumes"
        );
        return outputParser.parseVolumes(result.stdout());
    }

    @Override
    public void removeVolume(String volumeName) {
        String validName = validator.validateVolumeName(volumeName);
        executeOrThrow("volume", List.of("rm", validName), "remove volume '" + validName + "'");
    }

    @Override
    public List<DockerHubImageDto> searchHubImages(String query) {
        String validQuery = validator.validateSearchTerm(query);
        DockerCommandResult result = executeOrThrow(
                "search",
                List.of("--limit", "25", "--format", JSON_FORMAT, validQuery),
                "search Docker Hub for '" + validQuery + "'"
        );
        return outputParser.parseHubSearch(result.stdout());
    }

    @Override
    public ContainerLogsDto getContainerLogs(String containerId, int tail, boolean timestamps) {
        String validId = validator.validateContainerId(containerId);
        int boundedTail = validator.resolveLogTail(tail, DockerInputValidator.MAX_LOG_TAIL);

        List<String> args = new ArrayList<>();
        args.add("--tail");
        args.add(String.valueOf(boundedTail));
        if (timestamps) {
            args.add("--timestamps");
        }
        args.add(validId);

        DockerCommandResult result = executeOrThrow(
                "logs",
                args,
                "fetch logs for container '" + validId + "'"
        );

        List<LogLineDto> lines = new ArrayList<>();
        appendParsedLogLines(result.stdout(), "stdout", timestamps, lines);
        appendParsedLogLines(result.stderr(), "stderr", timestamps, lines);

        if (timestamps && !lines.isEmpty()) {
            lines.sort(Comparator.comparing(
                    line -> line.timestamp() != null ? line.timestamp() : "",
                    Comparator.naturalOrder()
            ));
        }

        boolean truncated = result.truncated();
        if (lines.size() > boundedTail) {
            lines = new ArrayList<>(lines.subList(lines.size() - boundedTail, lines.size()));
            truncated = true;
        }

        return new ContainerLogsDto(validId, boundedTail, truncated, lines);
    }

    @Override
    public Process startContainerLogStream(String containerId, int tail, boolean timestamps) throws IOException {
        String validId = validator.validateContainerId(containerId);
        int boundedTail = validator.resolveLogTail(tail, 100);

        List<String> args = new ArrayList<>();
        args.add("-f");
        args.add("--tail");
        args.add(String.valueOf(boundedTail));
        if (timestamps) {
            args.add("--timestamps");
        }
        args.add(validId);

        return commandExecutor.startStreamingProcess("logs", args);
    }

    private void appendParsedLogLines(String raw, String stream, boolean timestamps, List<LogLineDto> target) {
        if (raw == null || raw.isEmpty()) {
            return;
        }
        String[] split = raw.split("\\r?\\n");
        for (String line : split) {
            if (!line.isEmpty()) {
                target.add(outputParser.parseLogLine(line, stream, timestamps));
            }
        }
    }

    private DockerCommandResult executeOrThrow(String subcommand, List<String> args, String operationDescription) {
        Duration timeout = commandTimeout();
        DockerCommandResult result = commandExecutor.execute(subcommand, args, timeout);

        if (result.timedOut()) {
            throw new DockerOperationException(
                    "Docker command timed out after " + timeout.toSeconds() + "s while trying to " + operationDescription
            );
        }

        if (!result.isSuccess()) {
            String combinedError = !result.stderr().isBlank() ? result.stderr() : result.stdout();
            String normalized = combinedError.toLowerCase(Locale.ROOT);
            String summary = firstMeaningfulLine(combinedError);

            if (containsAny(normalized, UNAVAILABLE_INDICATORS)) {
                throw new DockerUnavailableException(
                        "Docker Engine is unavailable. Ensure Docker Desktop or Docker Engine is running. Details: " + summary
                );
            }
            if (containsAny(normalized, NOT_FOUND_INDICATORS)) {
                throw new ResourceNotFoundException(
                        summary.isBlank() ? "Docker resource not found while trying to " + operationDescription : summary
                );
            }
            throw new DockerOperationException(
                    summary.isBlank()
                            ? "Failed to " + operationDescription + " (exit code " + result.exitCode() + ")"
                            : "Failed to " + operationDescription + ": " + summary
            );
        }

        return result;
    }

    private Duration commandTimeout() {
        int seconds = settingsService.getSettings() != null
                ? settingsService.getSettings().dockerCommandTimeoutSeconds()
                : 15;
        return Duration.ofSeconds(Math.max(1, seconds));
    }

    private boolean containsAny(String text, List<String> indicators) {
        for (String indicator : indicators) {
            if (text.contains(indicator)) {
                return true;
            }
        }
        return false;
    }

    private String firstMeaningfulLine(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        return Arrays.stream(text.split("\\r?\\n"))
                .map(String::trim)
                .filter(line -> !line.isEmpty())
                .findFirst()
                .orElse("");
    }
}
