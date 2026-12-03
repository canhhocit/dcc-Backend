package com.dcc.environment.dto;

public record RootServerStatusEventDto(
        String envId,
        String name,
        String host,
        int port,
        String status,
        String previousStatus,
        String timestamp,
        long latencyMs,
        String error
) {
}
