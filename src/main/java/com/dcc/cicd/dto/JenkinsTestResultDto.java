package com.dcc.cicd.dto;

public record JenkinsTestResultDto(
        boolean reachable,
        String version,
        long latencyMs,
        String message
) {
}
