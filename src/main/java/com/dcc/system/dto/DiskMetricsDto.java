package com.dcc.system.dto;

public record DiskMetricsDto(
        String name,
        String mount,
        long totalBytes,
        long usedBytes,
        double usagePercent
) {
}
