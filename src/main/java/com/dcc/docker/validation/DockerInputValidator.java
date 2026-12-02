package com.dcc.docker.validation;

import com.dcc.common.exception.ValidationException;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.regex.Pattern;

@Component
public class DockerInputValidator {

    public static final int MAX_LOG_TAIL = 2000;
    public static final int MIN_LOG_TAIL = 1;

    public static final Set<String> ALLOWED_SUBCOMMANDS = Set.of(
            "info",
            "ps",
            "inspect",
            "start",
            "stop",
            "restart",
            "stats",
            "images",
            "pull",
            "rmi",
            "logs",
            "volume",
            "search"
    );

    private static final Pattern CONTAINER_ID_PATTERN =
            Pattern.compile("^[a-zA-Z0-9][a-zA-Z0-9_.-]{0,127}$");

    private static final Pattern IMAGE_ID_PATTERN =
            Pattern.compile("^(sha256:)?[a-fA-F0-9]{12,64}$");

    private static final Pattern IMAGE_REFERENCE_PATTERN =
            Pattern.compile("^([a-zA-Z0-9][a-zA-Z0-9.-]{0,100}:[0-9]{1,5}/)?[a-zA-Z0-9][a-zA-Z0-9._/-]{0,200}(:[a-zA-Z0-9._-]{1,128})?(@sha256:[a-fA-F0-9]{64})?$");

    private static final Pattern FORBIDDEN_CLI_CHARS =
            Pattern.compile("[;|&$`<>\\r\\n\\u0000]");

    public String validateSubcommand(String subcommand) {
        if (subcommand == null || !ALLOWED_SUBCOMMANDS.contains(subcommand)) {
            throw new ValidationException("Docker subcommand is not allowed: " + subcommand);
        }
        return subcommand;
    }

    public String validateContainerId(String containerId) {
        if (containerId == null || containerId.isEmpty()) {
            throw new ValidationException("Container ID or name must not be empty");
        }
        if (containerId.startsWith("-") || containsWhitespace(containerId)
                || !CONTAINER_ID_PATTERN.matcher(containerId).matches()) {
            throw new ValidationException("Invalid container ID or name format");
        }
        return containerId;
    }

    public String validateVolumeName(String volumeName) {
        if (volumeName == null || volumeName.isEmpty()) {
            throw new ValidationException("Volume name must not be empty");
        }
        if (volumeName.startsWith("-") || containsWhitespace(volumeName)
                || !CONTAINER_ID_PATTERN.matcher(volumeName).matches()) {
            throw new ValidationException("Invalid Docker volume name format");
        }
        return volumeName;
    }

    public String validateSearchTerm(String query) {
        if (query == null || query.isBlank()) {
            throw new ValidationException("Search query must not be empty");
        }
        String trimmed = query.trim();
        if (trimmed.length() > 80 || trimmed.startsWith("-") || containsWhitespace(trimmed)
                || !Pattern.matches("^[a-zA-Z0-9._/-]{1,80}$", trimmed)) {
            throw new ValidationException("Invalid Docker Hub search query");
        }
        return trimmed;
    }

    public String validateImageId(String imageId) {
        if (imageId == null || imageId.isEmpty()) {
            throw new ValidationException("Image ID must not be empty");
        }
        if (imageId.startsWith("-") || containsWhitespace(imageId)) {
            throw new ValidationException("Invalid image ID format");
        }
        if (IMAGE_ID_PATTERN.matcher(imageId).matches()) {
            return imageId;
        }
        if (isValidImageReference(imageId)) {
            return imageId;
        }
        throw new ValidationException("Invalid image ID or reference format");
    }

    public String validateImageReference(String reference) {
        if (reference == null || reference.isEmpty()) {
            throw new ValidationException("Image reference must not be empty");
        }
        if (!isValidImageReference(reference)) {
            throw new ValidationException("Invalid image reference format");
        }
        return reference;
    }

    public String validateDockerCliPath(String cliPath) {
        if (cliPath == null || cliPath.isBlank()) {
            return "docker";
        }
        String trimmed = cliPath.trim();
        if (trimmed.length() > 260 || FORBIDDEN_CLI_CHARS.matcher(trimmed).find()) {
            throw new ValidationException("Invalid Docker CLI path configuration");
        }
        return trimmed;
    }

    public int resolveLogTail(Integer requestedTail, int defaultTail) {
        if (requestedTail == null) {
            return Math.min(Math.max(defaultTail, MIN_LOG_TAIL), MAX_LOG_TAIL);
        }
        if (requestedTail < MIN_LOG_TAIL) {
            throw new ValidationException("Log tail must be at least " + MIN_LOG_TAIL);
        }
        return Math.min(requestedTail, MAX_LOG_TAIL);
    }

    private boolean isValidImageReference(String reference) {
        if (reference.length() > 256 || reference.startsWith("-") || containsWhitespace(reference)) {
            return false;
        }
        if (reference.contains("..") || reference.contains("//")
                || reference.endsWith("/") || reference.endsWith(":")) {
            return false;
        }
        return IMAGE_REFERENCE_PATTERN.matcher(reference).matches();
    }

    private boolean containsWhitespace(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (Character.isWhitespace(value.charAt(i))) {
                return true;
            }
        }
        return false;
    }
}
