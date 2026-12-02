package com.dcc.environment.dto;

public record VmTelemetryDto(
        String name,
        String state,
        String pid,
        Integer vcpus,
        Long rssBytes,
        Double rssPercent,
        Long currentMemoryBytes,
        Long maxMemoryBytes,
        Double cpuPercent,
        String startedAt,
        String linkedEnvId
) {
}
