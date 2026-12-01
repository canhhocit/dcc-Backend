package com.dcc.argocd.dto;

public record ArgoCdConnectionDto(
        String id,
        String name,
        String baseUrl,
        boolean insecureTls,
        boolean hasToken,
        String createdAt,
        String updatedAt
) {
}
