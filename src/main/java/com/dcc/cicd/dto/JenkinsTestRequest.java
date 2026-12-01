package com.dcc.cicd.dto;

public record JenkinsTestRequest(
        String connectionId,
        String baseUrl,
        String username,
        String apiToken,
        Boolean insecureTls
) {
}
