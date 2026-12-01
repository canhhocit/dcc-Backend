package com.dcc.environment.dto;

import com.dcc.vm.dto.VmServiceDetailDto;

import java.util.List;

public record EnvironmentSummaryDto(
        String envId,
        List<VmServiceDetailDto> pinnedServices,
        boolean healthChecked,
        String healthCheckUrl,
        Integer healthStatusCode,
        boolean healthHealthy,
        long healthLatencyMs,
        String healthBodySnippet
) {
}
