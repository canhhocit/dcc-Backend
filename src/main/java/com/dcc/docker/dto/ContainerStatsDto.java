package com.dcc.docker.dto;

public record ContainerStatsDto(
        String containerId,
        String name,
        double cpuPercent,
        long memoryUsageBytes,
        long memoryLimitBytes,
        double memoryPercent,
        long netInputBytes,
        long netOutputBytes,
        long blockInputBytes,
        long blockOutputBytes,
        int pids
) {
}
