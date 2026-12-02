package com.dcc.cloud.dto;

public record CloudConnectionDto(
        String id,
        String name,
        String provider,
        String layer,
        String baseUrl,
        String projectRef,
        String healthCheckUrl,
        boolean hasToken,
        String createdAt,
        String updatedAt
) {
}
