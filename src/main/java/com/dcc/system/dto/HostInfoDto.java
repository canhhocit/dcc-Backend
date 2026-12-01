package com.dcc.system.dto;

public record HostInfoDto(
        String hostname,
        String osName,
        String osVersion,
        String architecture,
        String cpuModel,
        int physicalCores,
        int logicalCores,
        long uptimeSeconds
) {
}
