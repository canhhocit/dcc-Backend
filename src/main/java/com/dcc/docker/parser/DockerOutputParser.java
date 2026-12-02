package com.dcc.docker.parser;

import com.dcc.common.exception.DockerOperationException;
import com.dcc.docker.dto.ContainerDetailDto;
import com.dcc.docker.dto.ContainerMountDto;
import com.dcc.docker.dto.ContainerPortDto;
import com.dcc.docker.dto.ContainerStatsDto;
import com.dcc.docker.dto.ContainerSummaryDto;
import com.dcc.docker.dto.DockerImageDto;
import com.dcc.docker.dto.DockerStatusDto;
import com.dcc.docker.dto.DockerVolumeDto;
import com.dcc.docker.dto.DockerHubImageDto;
import com.dcc.logs.dto.LogLineDto;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class DockerOutputParser {

    private static final Pattern BYTE_SIZE_PATTERN =
            Pattern.compile("^([0-9]+(?:\\.[0-9]+)?)\\s*([a-zA-Z]+)$");

    private static final Pattern RFC3339_PREFIX_PATTERN =
            Pattern.compile("^(\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:\\.\\d+)?(?:Z|[+-]\\d{2}:\\d{2}))(?:\\s(.*))?$");

    private final ObjectMapper objectMapper;

    public DockerOutputParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public DockerStatusDto parseDockerInfo(String json) {
        if (json == null || json.isBlank()) {
            return DockerStatusDto.unavailable("Docker daemon returned an empty response.");
        }
        try {
            JsonNode root = objectMapper.readTree(json.trim());
            JsonNode serverErrors = root.path("ServerErrors");
            if (serverErrors.isArray() && !serverErrors.isEmpty()) {
                String error = serverErrors.get(0).asText("Unable to connect to Docker daemon.");
                return DockerStatusDto.unavailable("Docker Engine is unavailable: " + error);
            }

            String serverVersion = textOrNull(root.get("ServerVersion"));
            if (serverVersion == null) {
                return DockerStatusDto.unavailable("Docker Engine is not running or unreachable.");
            }

            String apiVersion = textOrNull(root.get("ApiVersion"));
            if (apiVersion == null) {
                apiVersion = textOrNull(root.path("ClientInfo").get("ApiVersion"));
            }
            if (apiVersion == null) {
                apiVersion = textOrNull(root.path("ClientInfo").get("Version"));
            }

            String os = textOrNull(root.get("OperatingSystem"));
            String arch = textOrNull(root.get("Architecture"));
            int running = root.path("ContainersRunning").asInt(0);
            int paused = root.path("ContainersPaused").asInt(0);
            int stopped = root.path("ContainersStopped").asInt(0);
            int images = root.path("Images").asInt(0);

            return new DockerStatusDto(
                    true,
                    serverVersion,
                    apiVersion,
                    os,
                    arch,
                    running,
                    paused,
                    stopped,
                    images,
                    "Docker Engine is running (v" + serverVersion + ")"
            );
        } catch (JsonProcessingException ex) {
            return DockerStatusDto.unavailable("Unable to parse Docker Engine info response.");
        }
    }

    public List<ContainerSummaryDto> parseContainerList(String ndjson) {
        if (ndjson == null || ndjson.isBlank()) {
            return List.of();
        }
        List<ContainerSummaryDto> result = new ArrayList<>();
        for (String line : splitNonBlankLines(ndjson)) {
            JsonNode node = parseJsonLine(line, "container list");
            String id = node.path("ID").asText("");
            String shortId = toShortId(id);
            String name = stripLeadingSlash(node.path("Names").asText(""));
            String image = node.path("Image").asText("");
            String state = node.path("State").asText("unknown");
            String status = node.path("Status").asText("");
            String createdAt = node.path("CreatedAt").asText("");
            List<String> ports = parseSummaryPorts(node.path("Ports").asText(""));

            result.add(new ContainerSummaryDto(
                    id,
                    shortId,
                    name,
                    image,
                    state,
                    status,
                    createdAt,
                    ports
            ));
        }
        return result;
    }

    public ContainerDetailDto parseContainerDetail(String json) {
        if (json == null || json.isBlank()) {
            throw new DockerOperationException("Empty response from docker inspect");
        }
        try {
            JsonNode parsed = objectMapper.readTree(json.trim());
            JsonNode root = parsed.isArray() ? (parsed.isEmpty() ? null : parsed.get(0)) : parsed;
            if (root == null || root.isMissingNode() || root.isNull()) {
                throw new DockerOperationException("Container inspect returned no data");
            }

            String id = root.path("Id").asText("");
            String shortId = toShortId(id);
            String name = stripLeadingSlash(root.path("Name").asText(""));
            JsonNode config = root.path("Config");
            JsonNode stateNode = root.path("State");

            String image = textOrNull(config.get("Image"));
            if (image == null) {
                image = root.path("Image").asText("");
            }

            String state = stateNode.path("Status").asText("unknown");
            String status = buildInspectStatus(stateNode, state);
            String createdAt = root.path("Created").asText("");
            String startedAt = textOrNull(stateNode.get("StartedAt"));
            int restartCount = root.path("RestartCount").asInt(0);
            String platform = root.path("Platform").asText("");
            String command = extractCommand(root, config);

            // SECURITY: Expose environment variable names ONLY (never expose =VALUE)
            List<String> envKeys = extractEnvKeysOnly(config.path("Env"));

            List<ContainerMountDto> mounts = extractMounts(root.path("Mounts"));
            List<ContainerPortDto> ports = extractPorts(root.path("NetworkSettings").path("Ports"));
            List<String> networks = extractNetworks(root.path("NetworkSettings").path("Networks"));
            Map<String, String> labels = extractLabels(config.path("Labels"));

            return new ContainerDetailDto(
                    id,
                    shortId,
                    name,
                    image,
                    state,
                    status,
                    createdAt,
                    startedAt,
                    restartCount,
                    platform,
                    command,
                    envKeys,
                    mounts,
                    ports,
                    networks,
                    labels
            );
        } catch (JsonProcessingException ex) {
            throw new DockerOperationException("Failed to parse docker inspect output", ex);
        }
    }

    public List<ContainerStatsDto> parseContainerStats(String ndjson) {
        if (ndjson == null || ndjson.isBlank()) {
            return List.of();
        }
        List<ContainerStatsDto> stats = new ArrayList<>();
        for (String line : splitNonBlankLines(ndjson)) {
            JsonNode node = parseJsonLine(line, "container stats");
            String containerId = node.path("ID").asText("");
            if (containerId.isBlank()) {
                containerId = node.path("Container").asText("");
            }
            String name = stripLeadingSlash(node.path("Name").asText(""));
            double cpuPercent = parsePercent(node.path("CPUPerc").asText("0"));

            long[] memPair = parseBytePair(node.path("MemUsage").asText(""));
            double memPercent = parsePercent(node.path("MemPerc").asText("0"));
            long[] netPair = parseBytePair(node.path("NetIO").asText(""));
            long[] blockPair = parseBytePair(node.path("BlockIO").asText(""));
            int pids = parseIntSafe(node.path("PIDs").asText("0"));

            stats.add(new ContainerStatsDto(
                    containerId,
                    name,
                    cpuPercent,
                    memPair[0],
                    memPair[1],
                    memPercent,
                    netPair[0],
                    netPair[1],
                    blockPair[0],
                    blockPair[1],
                    pids
            ));
        }
        return stats;
    }

    public List<DockerImageDto> parseImages(String ndjson) {
        if (ndjson == null || ndjson.isBlank()) {
            return List.of();
        }
        List<DockerImageDto> images = new ArrayList<>();
        for (String line : splitNonBlankLines(ndjson)) {
            JsonNode node = parseJsonLine(line, "images");
            String id = node.path("ID").asText("");
            String shortId = toShortImageId(id);
            String repository = node.path("Repository").asText("<none>");
            String tag = node.path("Tag").asText("<none>");
            long sizeBytes = parseByteSize(node.path("Size").asText("0B"));
            String createdAt = node.path("CreatedAt").asText("");

            images.add(new DockerImageDto(
                    id,
                    shortId,
                    repository,
                    tag,
                    sizeBytes,
                    createdAt
            ));
        }
        return images;
    }

    public List<DockerVolumeDto> parseVolumes(String stdout) {
        List<DockerVolumeDto> volumes = new ArrayList<>();
        if (stdout == null || stdout.isBlank()) {
            return volumes;
        }
        for (String line : stdout.split("\\r?\\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            try {
                JsonNode node = objectMapper.readTree(trimmed);
                volumes.add(new DockerVolumeDto(
                        node.path("Name").asText(""),
                        node.path("Driver").asText(""),
                        node.path("Mountpoint").asText(""),
                        node.path("Scope").asText("local")
                ));
            } catch (Exception ignored) {
            }
        }
        return volumes;
    }

    public List<DockerHubImageDto> parseHubSearch(String stdout) {
        List<DockerHubImageDto> results = new ArrayList<>();
        if (stdout == null || stdout.isBlank()) {
            return results;
        }
        for (String line : stdout.split("\\r?\\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            try {
                JsonNode node = objectMapper.readTree(trimmed);
                int stars = 0;
                try {
                    stars = Integer.parseInt(node.path("StarCount").asText("0").trim());
                } catch (NumberFormatException ignored) {
                }
                String officialStr = node.path("IsOfficial").asText("");
                String autoStr = node.path("IsAutomated").asText("");
                results.add(new DockerHubImageDto(
                        node.path("Name").asText(""),
                        node.path("Description").asText(""),
                        stars,
                        "true".equalsIgnoreCase(officialStr) || "[OK]".equalsIgnoreCase(officialStr),
                        "true".equalsIgnoreCase(autoStr) || "[OK]".equalsIgnoreCase(autoStr)
                ));
            } catch (Exception ignored) {
            }
        }
        return results;
    }

    public LogLineDto parseLogLine(String rawLine, String stream, boolean timestampsRequested) {
        String safeStream = (stream == null || stream.isBlank()) ? "unknown" : stream;
        if (rawLine == null) {
            return new LogLineDto(null, safeStream, "");
        }
        if (timestampsRequested) {
            Matcher matcher = RFC3339_PREFIX_PATTERN.matcher(rawLine);
            if (matcher.matches()) {
                String timestamp = matcher.group(1);
                String message = matcher.group(2) != null ? matcher.group(2) : "";
                return new LogLineDto(timestamp, safeStream, message);
            }
        }
        return new LogLineDto(null, safeStream, rawLine);
    }

    public long parseByteSize(String value) {
        if (value == null) {
            return 0L;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty() || "--".equals(trimmed) || "N/A".equalsIgnoreCase(trimmed)) {
            return 0L;
        }
        Matcher matcher = BYTE_SIZE_PATTERN.matcher(trimmed);
        if (!matcher.matches()) {
            return 0L;
        }
        double number;
        try {
            number = Double.parseDouble(matcher.group(1));
        } catch (NumberFormatException ex) {
            return 0L;
        }

        String unit = matcher.group(2);
        double multiplier = switch (unit) {
            case "B", "b" -> 1.0;
            case "kB", "KB", "kb" -> 1_000.0;
            case "KiB", "kib", "KIB" -> 1_024.0;
            case "MB", "mb" -> 1_000_000.0;
            case "MiB", "mib", "MIB" -> 1_048_576.0;
            case "GB", "gb" -> 1_000_000_000.0;
            case "GiB", "gib", "GIB" -> 1_073_741_824.0;
            case "TB", "tb" -> 1_000_000_000_000.0;
            case "TiB", "tib", "TIB" -> 1_099_511_627_776.0;
            case "PB", "pb" -> 1_000_000_000_000_000.0;
            case "PiB", "pib", "PIB" -> 1_125_899_906_842_624.0;
            default -> switch (unit.toLowerCase(Locale.ROOT)) {
                case "k" -> 1_024.0;
                case "m" -> 1_048_576.0;
                case "g" -> 1_073_741_824.0;
                default -> 1.0;
            };
        };

        return Math.round(number * multiplier);
    }

    public double parsePercent(String value) {
        if (value == null) {
            return 0.0;
        }
        String trimmed = value.trim().replace("%", "").trim();
        if (trimmed.isEmpty() || "--".equals(trimmed) || "N/A".equalsIgnoreCase(trimmed)) {
            return 0.0;
        }
        try {
            return Double.parseDouble(trimmed);
        } catch (NumberFormatException ex) {
            return 0.0;
        }
    }

    private long[] parseBytePair(String pairText) {
        if (pairText == null || pairText.isBlank()) {
            return new long[]{0L, 0L};
        }
        String[] parts = pairText.split("/");
        if (parts.length < 2) {
            return new long[]{parseByteSize(pairText), 0L};
        }
        return new long[]{parseByteSize(parts[0]), parseByteSize(parts[1])};
    }

    private int parseIntSafe(String value) {
        if (value == null) {
            return 0;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty() || "--".equals(trimmed) || "N/A".equalsIgnoreCase(trimmed)) {
            return 0;
        }
        try {
            return Integer.parseInt(trimmed);
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    private JsonNode parseJsonLine(String line, String context) {
        try {
            return objectMapper.readTree(line);
        } catch (JsonProcessingException ex) {
            throw new DockerOperationException("Failed to parse Docker " + context + " output", ex);
        }
    }

    private List<String> splitNonBlankLines(String text) {
        return Arrays.stream(text.split("\\r?\\n"))
                .map(String::trim)
                .filter(line -> !line.isEmpty())
                .toList();
    }

    private List<String> parseSummaryPorts(String portsRaw) {
        if (portsRaw == null || portsRaw.isBlank()) {
            return List.of();
        }
        return Arrays.stream(portsRaw.split(","))
                .map(String::trim)
                .filter(entry -> !entry.isEmpty())
                .toList();
    }

    private String buildInspectStatus(JsonNode stateNode, String state) {
        if (stateNode.path("Running").asBoolean(false)) {
            return stateNode.path("Paused").asBoolean(false) ? "paused" : "running";
        }
        if ("exited".equalsIgnoreCase(state)) {
            int exitCode = stateNode.path("ExitCode").asInt(0);
            return "exited (" + exitCode + ")";
        }
        return state;
    }

    private String extractCommand(JsonNode root, JsonNode config) {
        List<String> parts = new ArrayList<>();
        appendStringArray(config.path("Entrypoint"), parts);
        appendStringArray(config.path("Cmd"), parts);
        if (!parts.isEmpty()) {
            return String.join(" ", parts);
        }
        String path = root.path("Path").asText("");
        if (!path.isBlank()) {
            parts.add(path);
        }
        appendStringArray(root.path("Args"), parts);
        return String.join(" ", parts);
    }

    private void appendStringArray(JsonNode node, List<String> target) {
        if (node != null && node.isArray()) {
            for (JsonNode item : node) {
                String text = item.asText("");
                if (!text.isEmpty()) {
                    target.add(text);
                }
            }
        }
    }

    private List<String> extractEnvKeysOnly(JsonNode envNode) {
        if (envNode == null || !envNode.isArray()) {
            return List.of();
        }
        Set<String> keys = new LinkedHashSet<>();
        for (JsonNode entry : envNode) {
            String raw = entry.asText("");
            if (raw.isBlank()) {
                continue;
            }
            int eqIndex = raw.indexOf('=');
            String key = (eqIndex >= 0 ? raw.substring(0, eqIndex) : raw).trim();
            if (!key.isEmpty()) {
                keys.add(key);
            }
        }
        return List.copyOf(keys);
    }

    private List<ContainerMountDto> extractMounts(JsonNode mountsNode) {
        if (mountsNode == null || !mountsNode.isArray()) {
            return List.of();
        }
        List<ContainerMountDto> mounts = new ArrayList<>();
        for (JsonNode mount : mountsNode) {
            mounts.add(new ContainerMountDto(
                    mount.path("Type").asText(""),
                    mount.path("Source").asText(""),
                    mount.path("Destination").asText(""),
                    mount.path("RW").asBoolean(false)
            ));
        }
        return mounts;
    }

    private List<ContainerPortDto> extractPorts(JsonNode portsNode) {
        if (portsNode == null || !portsNode.isObject()) {
            return List.of();
        }
        List<ContainerPortDto> ports = new ArrayList<>();
        Iterator<Map.Entry<String, JsonNode>> fields = portsNode.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            String[] portProto = entry.getKey().split("/", 2);
            String containerPort = portProto[0];
            String protocol = portProto.length > 1 ? portProto[1] : "tcp";

            JsonNode bindings = entry.getValue();
            if (bindings != null && bindings.isArray() && !bindings.isEmpty()) {
                for (JsonNode binding : bindings) {
                    ports.add(new ContainerPortDto(
                            containerPort,
                            binding.path("HostIp").asText(""),
                            binding.path("HostPort").asText(""),
                            protocol
                    ));
                }
            } else {
                ports.add(new ContainerPortDto(containerPort, "", "", protocol));
            }
        }
        return ports;
    }

    private List<String> extractNetworks(JsonNode networksNode) {
        if (networksNode == null || !networksNode.isObject()) {
            return List.of();
        }
        List<String> networks = new ArrayList<>();
        networksNode.fieldNames().forEachRemaining(networks::add);
        return networks;
    }

    private Map<String, String> extractLabels(JsonNode labelsNode) {
        if (labelsNode == null || !labelsNode.isObject()) {
            return Collections.emptyMap();
        }
        Map<String, String> labels = new LinkedHashMap<>();
        Iterator<Map.Entry<String, JsonNode>> fields = labelsNode.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            labels.put(entry.getKey(), entry.getValue().asText(""));
        }
        return labels;
    }

    private String toShortId(String id) {
        if (id == null) {
            return "";
        }
        return id.length() > 12 ? id.substring(0, 12) : id;
    }

    private String toShortImageId(String id) {
        if (id == null) {
            return "";
        }
        String normalized = id.startsWith("sha256:") ? id.substring("sha256:".length()) : id;
        return normalized.length() > 12 ? normalized.substring(0, 12) : normalized;
    }

    private String stripLeadingSlash(String name) {
        if (name == null) {
            return "";
        }
        return name.startsWith("/") ? name.substring(1) : name;
    }

    private String textOrNull(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        String text = node.asText();
        return (text == null || text.isBlank()) ? null : text;
    }
}
