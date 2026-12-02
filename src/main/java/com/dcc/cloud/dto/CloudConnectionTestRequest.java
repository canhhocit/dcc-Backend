package com.dcc.cloud.dto;

public record CloudConnectionTestRequest(
        String connectionId,
        String name,
        String provider,
        String layer,
        String baseUrl,
        String projectRef,
        String apiToken,
        String healthCheckUrl
) {
}
