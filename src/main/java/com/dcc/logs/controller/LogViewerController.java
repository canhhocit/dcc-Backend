package com.dcc.logs.controller;

import com.dcc.common.api.ApiResponse;
import com.dcc.common.exception.SshOperationException;
import com.dcc.environment.service.EnvironmentService;
import com.dcc.environment.service.ResolvedRemoteEnvironment;
import com.dcc.environment.ssh.SshClientService;
import com.dcc.environment.ssh.SshCommandResult;
import com.dcc.logs.dto.BackendLogsDto;
import com.dcc.logs.dto.FailoverEventDto;
import com.dcc.logs.dto.SiteStatusDto;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * REST controller for viewing logs from DC/DR environments
 */
@RestController
@RequestMapping("/api/v1/admin/logs")
public class LogViewerController {

    private static final Logger log = LoggerFactory.getLogger(LogViewerController.class);

    private final EnvironmentService environmentService;
    private final SshClientService sshClientService;

    public LogViewerController(EnvironmentService environmentService, SshClientService sshClientService) {
        this.environmentService = environmentService;
        this.sshClientService = sshClientService;
    }

    /**
     * Get backend service logs via journalctl
     */
    @GetMapping("/backend")
    public ApiResponse<BackendLogsDto> getBackendLogs(
            @RequestParam(name = "envId", required = true) String envId,
            @RequestParam(name = "lines", defaultValue = "100") int lines,
            @RequestParam(name = "unit", defaultValue = "wifi-backend.service") String unit
    ) {
        try {
            String siteName = getSiteName(envId);

            // Execute journalctl command
            String command = String.format("journalctl -u %s -n %d --no-pager", unit, lines);
            SshCommandResult result = executeRemoteCommand(envId, command);

            if (!result.isSuccess()) {
                return ApiResponse.error("LOG_FETCH_FAILED", "Failed to fetch logs: " + result.stderr());
            }

            return ApiResponse.ok(new BackendLogsDto(
                siteName,
                unit,
                result.stdout(),
                Instant.now()
            ));

        } catch (Exception e) {
            log.error("Error fetching backend logs from envId={}", envId, e);
            return ApiResponse.error("LOG_FETCH_FAILED", "Error fetching logs: " + e.getMessage());
        }
    }

    /**
     * Get failover/failback events from syslog
     */
    @GetMapping("/failover")
    public ApiResponse<List<FailoverEventDto>> getFailoverEvents(
            @RequestParam(name = "envId", required = true) String envId,
            @RequestParam(name = "lines", defaultValue = "50") int lines
    ) {
        try {
            // Search for FAILOVER, FAILBACK, WATCHDOG keywords in syslog/journalctl
            String command = String.format(
                "journalctl -n %d --no-pager | grep -E 'FAILOVER|FAILBACK|WATCHDOG|wifi-dr-watchdog|dc-failback|dr-failback' || true",
                lines * 2  // Get more lines then filter
            );

            SshCommandResult result = executeRemoteCommand(envId, command);

            if (!result.isSuccess() && !result.stdout().isEmpty()) {
                return ApiResponse.error("FAILOVER_EVENTS_FETCH_FAILED", "Failed to fetch failover events: " + result.stderr());
            }

            List<FailoverEventDto> events = parseFailoverEvents(result.stdout());

            // Limit to requested lines
            if (events.size() > lines) {
                events = events.subList(events.size() - lines, events.size());
            }

            return ApiResponse.ok(events);

        } catch (Exception e) {
            log.error("Error fetching failover events from envId={}", envId, e);
            return ApiResponse.error("FAILOVER_EVENTS_FETCH_FAILED", "Error fetching failover events: " + e.getMessage());
        }
    }

    /**
     * Get site status (DC/DR), backend service status, DB replication
     */
    @GetMapping("/site-status")
    public ApiResponse<SiteStatusDto> getSiteStatus(
            @RequestParam(name = "envId", required = true) String envId
    ) {
        try {
            String siteName = getSiteName(envId);
            String hostname = getHostname(envId);

            // Check backend service status
            String backendStatus = getServiceStatus(envId, "wifi-backend.service");

            // Check DB replication status
            String dbReplication = getDbReplicationStatus(envId, siteName);

            return ApiResponse.ok(new SiteStatusDto(
                siteName,
                hostname,
                backendStatus,
                dbReplication,
                Instant.now()
            ));

        } catch (Exception e) {
            log.error("Error fetching site status from envId={}", envId, e);
            return ApiResponse.error("SITE_STATUS_FETCH_FAILED", "Error fetching site status: " + e.getMessage());
        }
    }

    // Helper methods

    private String getSiteName(String envId) {
        // Try to infer from environment name or config
        // Could be enhanced to read SITE_NAME from .env file
        if (envId.toLowerCase().contains("dc")) {
            return "DC";
        } else if (envId.toLowerCase().contains("dr")) {
            return "DR";
        }
        return "UNKNOWN";
    }

    private String getHostname(String envId) {
        try {
            SshCommandResult result = executeRemoteCommand(envId, "hostname");
            return result.isSuccess() ? result.stdout().trim() : "unknown";
        } catch (Exception e) {
            return "unknown";
        }
    }

    private String getServiceStatus(String envId, String unit) {
        try {
            SshCommandResult result = executeRemoteCommand(envId, "systemctl is-active " + unit);
            return result.isSuccess() ? result.stdout().trim() : "unknown";
        } catch (Exception e) {
            return "unknown";
        }
    }

    private String getDbReplicationStatus(String envId, String siteName) {
        try {
            if ("DC".equals(siteName)) {
                // Check if primary has active replication slot
                SshCommandResult result = executeRemoteCommand(envId,
                    "sudo -u postgres psql -t -c \"SELECT state FROM pg_stat_replication WHERE application_name='walreceiver' LIMIT 1;\" 2>/dev/null || echo 'N/A'"
                );
                String state = result.stdout().trim();
                return state.isEmpty() ? "no standby" : state;
            } else if ("DR".equals(siteName)) {
                // Check if standby is streaming
                SshCommandResult result = executeRemoteCommand(envId,
                    "sudo -u postgres psql -t -c \"SELECT status FROM pg_stat_wal_receiver LIMIT 1;\" 2>/dev/null || echo 'N/A'"
                );
                String status = result.stdout().trim();
                return status.isEmpty() ? "not streaming" : status;
            }
            return "N/A";
        } catch (Exception e) {
            return "error: " + e.getMessage();
        }
    }

    private SshCommandResult executeRemoteCommand(String envId, String command) {
        ResolvedRemoteEnvironment resolved = environmentService.resolveRemoteEnvironment(envId);

        return sshClientService.exec(
            resolved.connectionSpec(),
            command,
            java.time.Duration.ofSeconds(30)
        );
    }

    private List<FailoverEventDto> parseFailoverEvents(String logs) {
        List<FailoverEventDto> events = new ArrayList<>();

        if (logs == null || logs.isBlank()) {
            return events;
        }

        // Parse journalctl format: "Dec 04 14:01:40 hostname process[pid]: message"
        // or syslog format: "Dec 04 14:01:40 hostname message"
        Pattern pattern = Pattern.compile("^(\\w+\\s+\\d+\\s+\\d+:\\d+:\\d+)\\s+(\\S+)\\s+(.+)$");

        String[] lines = logs.split("\n");
        for (String line : lines) {
            if (line.isBlank()) continue;

            Matcher matcher = pattern.matcher(line.trim());
            if (matcher.find()) {
                String timestamp = matcher.group(1);
                String hostname = matcher.group(2);
                String message = matcher.group(3);

                // Determine event type
                String eventType = "INFO";
                if (message.toUpperCase().contains("FAILOVER")) {
                    eventType = "FAILOVER";
                } else if (message.toUpperCase().contains("FAILBACK")) {
                    eventType = "FAILBACK";
                } else if (message.toUpperCase().contains("WATCHDOG")) {
                    eventType = "WATCHDOG";
                }

                events.add(new FailoverEventDto(timestamp, hostname, message, eventType));
            } else {
                // Fallback: treat whole line as message
                events.add(new FailoverEventDto("", "", line, "INFO"));
            }
        }

        return events;
    }
}
