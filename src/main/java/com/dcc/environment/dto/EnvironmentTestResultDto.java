package com.dcc.environment.dto;

public record EnvironmentTestResultDto(
        boolean reachable,
        String hostname,
        String osName,
        String kernel,
        boolean dockerAvailable,
        String dockerVersion,
        String hostFingerprint,
        long latencyMs,
        String message
) {
}
