package com.dcc.system.dto;

import java.time.Instant;
import java.util.List;

public record SystemMetricsSnapshot(
        Instant timestamp,
        double cpuUsagePercent,
        long memoryUsedBytes,
        long memoryTotalBytes,
        double memoryUsagePercent,
        long diskUsedBytes,
        long diskTotalBytes,
        double diskUsagePercent,
        double networkRxBytesPerSec,
        double networkTxBytesPerSec,
        List<DiskMetricsDto> disks
) {
    public SystemMetricsSnapshot {
        disks = disks == null ? List.of() : List.copyOf(disks);
    }
}
