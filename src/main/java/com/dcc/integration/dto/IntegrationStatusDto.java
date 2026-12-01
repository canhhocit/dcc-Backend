package com.dcc.integration.dto;

public record IntegrationStatusDto(
        String id,
        String name,
        String category,
        String status,
        boolean available,
        String phase,
        String description
) {
}
