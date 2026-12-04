package com.dcc.logs.dto;

import java.time.Instant;

/**
 * Backend service logs response
 */
public record BackendLogsDto(
    String site,
    String service,
    String logs,
    Instant timestamp
) {}
