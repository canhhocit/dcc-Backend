package com.dcc.cicd.dto;

public record JenkinsConnectionDto(
        String id,
        String name,
        String baseUrl,
        String username,
        boolean insecureTls,
        boolean hasToken,
        String createdAt,
        String updatedAt
) {
}
