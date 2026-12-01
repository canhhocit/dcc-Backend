package com.dcc.cicd.dto;

public record DeployMonitorStatusDto(
        String monitorId,
        String name,
        String jobName,
        boolean jenkinsConnected,
        Integer lastBuildNumber,
        String lastBuildResult,
        boolean lastBuildBuilding,
        Long lastBuildTimestamp,
        Long lastBuildDurationMs,
        boolean serviceChecked,
        String serviceUnit,
        String serviceActiveState,
        String serviceSubState,
        String serviceActiveSince,
        boolean healthChecked,
        Integer healthStatusCode,
        boolean healthHealthy,
        Long healthLatencyMs,
        String healthBodySnippet,
        String overallStatus,
        String checkedAt,
        String message
) {
}
