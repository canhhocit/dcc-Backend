package com.dcc.vm.dto;

public record VmServiceDetailDto(
        String unit,
        String activeState,
        String subState,
        long mainPid,
        Long memoryCurrentBytes,
        String activeEnterTimestamp,
        String fragmentPath,
        String statusOutput
) {
}
