package com.dcc.vm.dto;

import com.dcc.logs.dto.LogLineDto;

import java.util.List;

public record VmLogsDto(
        String envId,
        String unit,
        int tail,
        boolean truncated,
        List<LogLineDto> lines
) {
}
