package com.dcc.argocd.dto;

public record ArgoCdTestResultDto(
        boolean reachable,
        String version,
        long latencyMs,
        String message
) {
}
