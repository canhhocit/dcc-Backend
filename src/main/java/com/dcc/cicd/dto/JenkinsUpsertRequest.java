package com.dcc.cicd.dto;

public record JenkinsUpsertRequest(
        String name,
        String baseUrl,
        String username,
        String apiToken,
        Boolean insecureTls
) {
}
