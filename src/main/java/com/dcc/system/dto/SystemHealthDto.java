package com.dcc.system.dto;

import java.time.Instant;

public record SystemHealthDto(
        String status,
        String version,
        long uptimeSeconds,
        Instant timestamp
) {
}
