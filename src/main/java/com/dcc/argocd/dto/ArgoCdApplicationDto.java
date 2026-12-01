package com.dcc.argocd.dto;

public record ArgoCdApplicationDto(
        String name,
        String project,
        String namespace,
        String repoUrl,
        String path,
        String targetRevision,
        String syncStatus,
        String healthStatus,
        String currentRevision,
        String operationPhase
) {
}
