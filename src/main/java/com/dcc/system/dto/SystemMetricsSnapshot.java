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
        List<DiskMetricsDto> disks,
        int activeConnections,
        double loadAverage1m
) {
    public SystemMetricsSnapshot {
        disks = disks == null ? List.of() : List.copyOf(disks);
        activeConnections = Math.max(0, activeConnections);
        loadAverage1m = Math.max(0.0, loadAverage1m);
    }

    public SystemMetricsSnapshot(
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
        this(
                timestamp,
                cpuUsagePercent,
                memoryUsedBytes,
                memoryTotalBytes,
                memoryUsagePercent,
                diskUsedBytes,
                diskTotalBytes,
                diskUsagePercent,
                networkRxBytesPerSec,
                networkTxBytesPerSec,
                disks,
                0,
                0.0
        );
    }
}
