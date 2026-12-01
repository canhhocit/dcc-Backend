package com.dcc.vm.service;

import com.dcc.audit.service.AuditService;
import com.dcc.common.exception.SshOperationException;
import com.dcc.common.exception.ValidationException;
import com.dcc.docker.validation.DockerInputValidator;
import com.dcc.environment.service.EnvironmentService;
import com.dcc.environment.service.ResolvedRemoteEnvironment;
import com.dcc.environment.ssh.SshClientService;
import com.dcc.environment.ssh.SshCommandResult;
import com.dcc.environment.ssh.SshShellQuoter;
import com.dcc.environment.ssh.SshStreamHandle;
import com.dcc.logs.dto.LogLineDto;
import com.dcc.logs.dto.LogStreamStatusDto;
import com.dcc.settings.service.SettingsService;
import com.dcc.vm.dto.VmLogsDto;
import com.dcc.vm.dto.VmServiceDetailDto;
import com.dcc.vm.dto.VmServiceDto;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Read-only systemd service inspection and live journalctl streaming over SSH
 * for remote Ubuntu/Linux VMs. All unit names are strictly validated and quoted.
 */
@Service
public class VmServiceManager {

    private static final Logger log = LoggerFactory.getLogger(VmServiceManager.class);
    private static final Pattern UNIT_NAME_PATTERN = Pattern.compile("^[a-zA-Z0-9_.@-]{1,128}$");
    private static final Pattern LOG_FILE_PATH_PATTERN = Pattern.compile("^/[a-zA-Z0-9._/@-]{1,255}$");
    private static final Pattern SHORT_ISO_LINE = Pattern.compile("^(\\d{4}-\\d{2}-\\d{2}T\\S+)\\s+(.*)$");
    private static final int MAX_ACTIVE_STREAMS = 12;
    private static final long SSE_TIMEOUT_MS = 30L * 60L * 1000L;
    private static final int MAX_LINE_LENGTH = 65_536;

    private final EnvironmentService environmentService;
    private final SshClientService sshClientService;
    private final DockerInputValidator validator;
    private final SettingsService settingsService;
    private final AuditService auditService;
    private final Duration commandTimeout;
    private final ThreadPoolExecutor streamExecutor;
    private final Set<SshStreamHandle> activeStreams = ConcurrentHashMap.newKeySet();

    public VmServiceManager(
            EnvironmentService environmentService,
            SshClientService sshClientService,
            DockerInputValidator validator,
            SettingsService settingsService,
            AuditService auditService,
            @Value("${dcc.ssh.command-timeout-seconds:15}") int commandTimeoutSeconds
    ) {
        this.environmentService = environmentService;
        this.sshClientService = sshClientService;
        this.validator = validator;
        this.settingsService = settingsService;
        this.auditService = auditService;
        this.commandTimeout = Duration.ofSeconds(Math.max(5, commandTimeoutSeconds));

        AtomicInteger counter = new AtomicInteger(1);
        this.streamExecutor = new ThreadPoolExecutor(
                2,
                MAX_ACTIVE_STREAMS * 2,
                60L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(MAX_ACTIVE_STREAMS * 2),
                runnable -> {
                    Thread t = new Thread(runnable, "vm-journal-stream-" + counter.getAndIncrement());
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.AbortPolicy()
        );
    }

    public List<VmServiceDto> listServices(String envId) {
        ResolvedRemoteEnvironment env = requireRemoteEnv(envId);
        String cmd = "systemctl list-units --type=service --all --no-pager --no-legend --plain 2>/dev/null || true";
        SshCommandResult res = sshClientService.exec(env.connectionSpec(), cmd, commandTimeout);
        if (res.timedOut()) {
            throw new SshOperationException("SSH_TIMEOUT", "Timed out listing systemd services on " + env.name());
        }
        return parseServiceList(res.stdout());
    }

    public VmServiceDetailDto getServiceDetail(String envId, String unit) {
        ResolvedRemoteEnvironment env = requireRemoteEnv(envId);
        String validUnit = validateUnitName(unit);
        String qUnit = SshShellQuoter.quote(validUnit);
        String cmd = "echo '===SHOW==='; systemctl show " + qUnit
                + " --property=Id,ActiveState,SubState,MainPID,MemoryCurrent,ActiveEnterTimestamp,FragmentPath --no-pager 2>/dev/null || true; "
                + "echo '===STATUS==='; systemctl status " + qUnit + " --no-pager -n 15 2>&1 || true";

        SshCommandResult res = sshClientService.exec(env.connectionSpec(), cmd, commandTimeout);
        if (res.timedOut()) {
            throw new SshOperationException("SSH_TIMEOUT", "Timed out inspecting service " + validUnit);
        }
        return parseServiceDetail(validUnit, res.stdout());
    }

    public VmLogsDto getServiceLogs(String envId, String unit, Integer tail) {
        ResolvedRemoteEnvironment env = requireRemoteEnv(envId);
        String validUnit = validateUnitName(unit);
        int defaultTail = settingsService.getSettings() != null ? settingsService.getSettings().defaultLogTail() : 200;
        int effectiveTail = validator.resolveLogTail(tail, defaultTail);

        String cmd = SshShellQuoter.buildCommand("journalctl", List.of(
                "-u", validUnit,
                "-n", String.valueOf(effectiveTail),
                "--no-pager",
                "-o", "short-iso"
        ));
        SshCommandResult res = sshClientService.exec(env.connectionSpec(), cmd, commandTimeout);
        if (res.timedOut()) {
            throw new SshOperationException("SSH_TIMEOUT", "Timed out reading journalctl logs for " + validUnit);
        }
        if (res.exitCode() != 0 && (res.stdout() == null || res.stdout().isBlank())) {
            String err = res.stderr() != null && !res.stderr().isBlank()
                    ? res.stderr().trim()
                    : "Failed to read journalctl logs (exit " + res.exitCode() + ")";
            throw new SshOperationException("VM_LOG_READ_FAILED", err);
        }

        List<LogLineDto> lines = parseJournalLines(res.stdout());
        return new VmLogsDto(env.id(), validUnit, effectiveTail, res.truncated(), lines);
    }

    public SseEmitter streamServiceLogs(String envId, String unit, Integer tail) {
        ResolvedRemoteEnvironment env = requireRemoteEnv(envId);
        String validUnit = validateUnitName(unit);
        int effectiveTail = validator.resolveLogTail(tail, 100);

        if (activeStreams.size() >= MAX_ACTIVE_STREAMS) {
            throw new SshOperationException("VM_STREAM_LIMIT", "Maximum concurrent VM log streams reached (" + MAX_ACTIVE_STREAMS + ")");
        }

        String cmd = SshShellQuoter.buildCommand("journalctl", List.of(
                "-u", validUnit,
                "-f",
                "-n", String.valueOf(effectiveTail),
                "--no-pager",
                "-o", "short-iso"
        ));

        SshStreamHandle handle = sshClientService.execStream(env.connectionSpec(), cmd);
        activeStreams.add(handle);

        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        AtomicBoolean closed = new AtomicBoolean(false);
        Object sendLock = new Object();

        Runnable cleanup = () -> {
            if (closed.compareAndSet(false, true)) {
                activeStreams.remove(handle);
                handle.close();
            }
        };

        emitter.onCompletion(cleanup);
        emitter.onTimeout(() -> {
            cleanup.run();
            completeQuietly(emitter);
        });
        emitter.onError(ex -> cleanup.run());

        boolean ok = sendEvent(emitter, sendLock, "status",
                new LogStreamStatusDto(true, "Streaming journalctl for " + validUnit + " on " + env.name()),
                closed, cleanup);
        if (!ok) {
            completeQuietly(emitter);
            return emitter;
        }

        AtomicInteger remaining = new AtomicInteger(2);
        try {
            streamExecutor.execute(() -> pump(handle.getStdout(), "stdout", emitter, sendLock, closed, cleanup, remaining));
            streamExecutor.execute(() -> pump(handle.getStderr(), "stderr", emitter, sendLock, closed, cleanup, remaining));
        } catch (RejectedExecutionException ex) {
            cleanup.run();
            completeQuietly(emitter);
            throw new SshOperationException("VM_STREAM_SATURATED", "Log streaming executor is busy");
        }

        return emitter;
    }

    public Map<String, Object> restartService(String envId, String unit) {
        ResolvedRemoteEnvironment env = requireRemoteEnv(envId);
        String validUnit = validateUnitName(unit);
        String qUnit = SshShellQuoter.quote(validUnit);
        // Non-interactive: try direct systemctl (root) or passwordless sudo -n
        String cmd = "if [ \"$(id -u)\" -eq 0 ]; then systemctl restart " + qUnit
                + "; else sudo -n systemctl restart " + qUnit + "; fi";
        try {
            SshCommandResult res = sshClientService.exec(env.connectionSpec(), cmd, commandTimeout);
            if (res.timedOut() || res.exitCode() != 0) {
                String err = res.timedOut()
                        ? "Timed out restarting " + validUnit
                        : (res.stderr() != null && !res.stderr().isBlank() ? res.stderr().trim() : "Exit code " + res.exitCode());
                auditService.record("VM_SERVICE_RESTART", "VM_SERVICE", validUnit, "FAILED",
                        "[" + env.name() + "] " + err);
                throw new SshOperationException("VM_SERVICE_RESTART_FAILED",
                        "Failed to restart " + validUnit + " on " + env.name() + ": " + err);
            }
            auditService.record("VM_SERVICE_RESTART", "VM_SERVICE", validUnit, "SUCCESS",
                    "Restarted " + validUnit + " on " + env.name());
            return Map.of("unit", validUnit, "restarted", true, "message", "Restarted " + validUnit);
        } catch (SshOperationException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            auditService.record("VM_SERVICE_RESTART", "VM_SERVICE", validUnit, "FAILED", ex.getMessage());
            throw ex;
        }
    }

    public VmLogsDto getFileLogs(String envId, String path, Integer tail) {
        ResolvedRemoteEnvironment env = requireRemoteEnv(envId);
        String validPath = validateLogFilePath(path);
        int defaultTail = settingsService.getSettings() != null ? settingsService.getSettings().defaultLogTail() : 200;
        int effectiveTail = validator.resolveLogTail(tail, defaultTail);

        String cmd = SshShellQuoter.buildCommand("tail", List.of("-n", String.valueOf(effectiveTail), validPath));
        SshCommandResult res = sshClientService.exec(env.connectionSpec(), cmd, commandTimeout);
        if (res.timedOut()) {
            throw new SshOperationException("SSH_TIMEOUT", "Timed out reading log file " + validPath);
        }
        if (res.exitCode() != 0 && (res.stdout() == null || res.stdout().isBlank())) {
            String err = res.stderr() != null && !res.stderr().isBlank()
                    ? res.stderr().trim()
                    : "Failed to read file (exit " + res.exitCode() + ")";
            throw new SshOperationException("VM_FILE_LOG_FAILED", err);
        }
        List<LogLineDto> lines = new ArrayList<>();
        if (res.stdout() != null) {
            for (String line : res.stdout().split("\\r?\\n")) {
                if (!line.isEmpty()) {
                    lines.add(new LogLineDto(null, "stdout", line));
                }
            }
        }
        return new VmLogsDto(env.id(), validPath, effectiveTail, res.truncated(), lines);
    }

    public SseEmitter streamFileLogs(String envId, String path, Integer tail) {
        ResolvedRemoteEnvironment env = requireRemoteEnv(envId);
        String validPath = validateLogFilePath(path);
        int effectiveTail = validator.resolveLogTail(tail, 100);
        if (activeStreams.size() >= MAX_ACTIVE_STREAMS) {
            throw new SshOperationException("VM_STREAM_LIMIT", "Maximum concurrent VM log streams reached (" + MAX_ACTIVE_STREAMS + ")");
        }
        String cmd = SshShellQuoter.buildCommand("tail", List.of("-n", String.valueOf(effectiveTail), "-F", validPath));
        return openSshLogStream(env, validPath, cmd);
    }

    public String validateLogFilePath(String path) {
        if (path == null || path.isBlank()) {
            throw new ValidationException("Log file path is required");
        }
        String trimmed = path.trim();
        if (trimmed.contains("..") || !LOG_FILE_PATH_PATTERN.matcher(trimmed).matches()) {
            throw new ValidationException("Invalid log file path (must be an absolute path like /var/log/nginx/error.log): " + trimmed);
        }
        return trimmed;
    }

    private SseEmitter openSshLogStream(ResolvedRemoteEnvironment env, String targetLabel, String cmd) {
        SshStreamHandle handle = sshClientService.execStream(env.connectionSpec(), cmd);
        activeStreams.add(handle);

        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        AtomicBoolean closed = new AtomicBoolean(false);
        Object sendLock = new Object();

        Runnable cleanup = () -> {
            if (closed.compareAndSet(false, true)) {
                activeStreams.remove(handle);
                handle.close();
            }
        };

        emitter.onCompletion(cleanup);
        emitter.onTimeout(() -> {
            cleanup.run();
            completeQuietly(emitter);
        });
        emitter.onError(ex -> cleanup.run());

        boolean ok = sendEvent(emitter, sendLock, "status",
                new LogStreamStatusDto(true, "Streaming " + targetLabel + " on " + env.name()),
                closed, cleanup);
        if (!ok) {
            completeQuietly(emitter);
            return emitter;
        }

        AtomicInteger remaining = new AtomicInteger(2);
        try {
            streamExecutor.execute(() -> pump(handle.getStdout(), "stdout", emitter, sendLock, closed, cleanup, remaining));
            streamExecutor.execute(() -> pump(handle.getStderr(), "stderr", emitter, sendLock, closed, cleanup, remaining));
        } catch (RejectedExecutionException ex) {
            cleanup.run();
            completeQuietly(emitter);
            throw new SshOperationException("VM_STREAM_SATURATED", "Log streaming executor is busy");
        }
        return emitter;
    }

    public String validateUnitName(String unit) {
        if (unit == null || unit.isBlank()) {
            throw new ValidationException("Systemd unit name is required");
        }
        String trimmed = unit.trim();
        if (trimmed.startsWith("-") || trimmed.contains("..") || !UNIT_NAME_PATTERN.matcher(trimmed).matches()) {
            throw new ValidationException("Invalid systemd unit name: " + trimmed);
        }
        return trimmed;
    }

    private ResolvedRemoteEnvironment requireRemoteEnv(String envId) {
        if (environmentService.isLocal(envId)) {
            throw new ValidationException("VM systemd monitoring requires selecting a remote SSH Linux server");
        }
        return environmentService.resolveRemoteEnvironment(envId);
    }

    static List<VmServiceDto> parseServiceList(String stdout) {
        List<VmServiceDto> services = new ArrayList<>();
        if (stdout == null || stdout.isBlank()) {
            return services;
        }
        for (String raw : stdout.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.isEmpty()) {
                continue;
            }
            String[] parts = line.split("\\s+", 5);
            if (parts.length < 4) {
                continue;
            }
            services.add(new VmServiceDto(
                    parts[0],
                    parts[1],
                    parts[2],
                    parts[3],
                    parts.length >= 5 ? parts[4] : ""
            ));
        }
        return services;
    }

    static VmServiceDetailDto parseServiceDetail(String unit, String stdout) {
        String showSection = stdout != null ? stdout : "";
        String statusSection = "";
        int statusIdx = showSection.indexOf("===STATUS===");
        if (statusIdx >= 0) {
            statusSection = showSection.substring(statusIdx + "===STATUS===".length()).trim();
            showSection = showSection.substring(0, statusIdx);
        }
        showSection = showSection.replace("===SHOW===", "").trim();

        Map<String, String> props = new LinkedHashMap<>();
        for (String line : showSection.split("\\r?\\n")) {
            int eq = line.indexOf('=');
            if (eq > 0) {
                props.put(line.substring(0, eq).trim(), line.substring(eq + 1).trim());
            }
        }

        long mainPid = parseLongOrZero(props.get("MainPID"));
        Long memoryBytes = parseOptionalMemory(props.get("MemoryCurrent"));

        return new VmServiceDetailDto(
                props.getOrDefault("Id", unit),
                props.getOrDefault("ActiveState", "unknown"),
                props.getOrDefault("SubState", "unknown"),
                mainPid,
                memoryBytes,
                blankToNull(props.get("ActiveEnterTimestamp")),
                blankToNull(props.get("FragmentPath")),
                statusSection
        );
    }

    static List<LogLineDto> parseJournalLines(String raw) {
        List<LogLineDto> lines = new ArrayList<>();
        if (raw == null || raw.isBlank()) {
            return lines;
        }
        for (String line : raw.split("\\r?\\n")) {
            if (!line.isEmpty()) {
                lines.add(parseJournalLine(line, "stdout"));
            }
        }
        return lines;
    }

    static LogLineDto parseJournalLine(String line, String stream) {
        Matcher m = SHORT_ISO_LINE.matcher(line);
        if (m.matches()) {
            return new LogLineDto(m.group(1), stream, m.group(2));
        }
        return new LogLineDto(null, stream, line);
    }

    private void pump(
            InputStream stream,
            String streamName,
            SseEmitter emitter,
            Object sendLock,
            AtomicBoolean closed,
            Runnable cleanup,
            AtomicInteger remaining
    ) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String rawLine;
            while (!closed.get() && (rawLine = reader.readLine()) != null) {
                String safeLine = rawLine.length() > MAX_LINE_LENGTH
                        ? rawLine.substring(0, MAX_LINE_LENGTH) + "... [truncated]"
                        : rawLine;
                LogLineDto dto = parseJournalLine(safeLine, streamName);
                if (!sendEvent(emitter, sendLock, "log", dto, closed, cleanup)) {
                    break;
                }
            }
        } catch (IOException ex) {
            if (!closed.get()) {
                log.debug("VM journal {} reader ended: {}", streamName, ex.getMessage());
            }
        } finally {
            if (remaining.decrementAndGet() == 0 && !closed.get()) {
                sendEvent(emitter, sendLock, "status", new LogStreamStatusDto(false, "VM log stream ended"), closed, cleanup);
                completeQuietly(emitter);
                cleanup.run();
            }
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
                cleanup.run();
                return false;
            }
        }
    }

    private void completeQuietly(SseEmitter emitter) {
        try {
            emitter.complete();
        } catch (Exception ignored) {
        }
    }

    private static long parseLongOrZero(String val) {
        if (val == null || val.isBlank()) {
            return 0L;
        }
        try {
            return Long.parseLong(val.trim());
        } catch (NumberFormatException ex) {
            return 0L;
        }
    }

    private static Long parseOptionalMemory(String val) {
        if (val == null || val.isBlank() || "[not set]".equals(val) || "18446744073709551615".equals(val)) {
            return null;
        }
        try {
            long parsed = Long.parseLong(val.trim());
            return parsed >= 0 ? parsed : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String blankToNull(String val) {
        return (val == null || val.isBlank()) ? null : val.trim();
    }

    @PreDestroy
    public void shutdown() {
        for (SshStreamHandle handle : activeStreams) {
            handle.close();
        }
        activeStreams.clear();
        streamExecutor.shutdownNow();
    }
}
