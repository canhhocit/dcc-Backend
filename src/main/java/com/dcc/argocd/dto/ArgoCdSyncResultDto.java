package com.dcc.argocd.dto;

public record ArgoCdSyncResultDto(
        String connectionId,
        String applicationName,
        boolean synced,
        String message
) {
}
