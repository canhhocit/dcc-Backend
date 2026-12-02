package com.dcc.cloud.dto;

public record CloudResourceDto(
        String id,
        String connectionId,
        String connectionName,
        String provider,
        String layer,
        String name,
        String status,
        String url,
        String branch,
        String commit,
        String region,
        String updatedAt,
        String details,
        boolean redeployable
) {
}
