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
        double loadAverage1m,
        long interactionsLastMinute
) {
    public SystemMetricsSnapshot {
        disks = disks == null ? List.of() : List.copyOf(disks);
        activeConnections = Math.max(0, activeConnections);
        loadAverage1m = Math.max(0.0, loadAverage1m);
        interactionsLastMinute = Math.max(0L, interactionsLastMinute);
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
            List<DiskMetricsDto> disks,
            int activeConnections,
            double loadAverage1m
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
                activeConnections,
                loadAverage1m,
                0L
        );
    }

    public SystemMetricsSnapshot withInteractionsLastMinute(long count) {
        return new SystemMetricsSnapshot(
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
                activeConnections,
                loadAverage1m,
                count
        );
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
