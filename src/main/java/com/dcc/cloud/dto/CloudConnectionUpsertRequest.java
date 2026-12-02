package com.dcc.cloud.dto;

public record CloudConnectionUpsertRequest(
        String name,
        String provider,
        String layer,
        String baseUrl,
        String projectRef,
        String apiToken,
        String healthCheckUrl
) {
}
