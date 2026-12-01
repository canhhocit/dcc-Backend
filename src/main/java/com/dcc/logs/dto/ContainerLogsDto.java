package com.dcc.logs.dto;

import java.util.List;

public record ContainerLogsDto(
        String containerId,
        int tail,
        boolean truncated,
        List<LogLineDto> lines
) {
}
