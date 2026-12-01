package com.dcc.system.dto;

public record SystemOverviewDto(
        HostInfoDto host,
        SystemMetricsSnapshot snapshot
) {
}
