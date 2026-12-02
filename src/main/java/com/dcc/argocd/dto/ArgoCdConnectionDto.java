package com.dcc.argocd.dto;

public record ArgoCdConnectionDto(
        String id,
        String name,
        String baseUrl,
        String authType,
        String username,
        boolean insecureTls,
        boolean hasToken,
        boolean hasPassword,
        String createdAt,
        String updatedAt
) {
}
