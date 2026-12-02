package com.dcc.argocd.dto;

public record ArgoCdUpsertRequest(
        String name,
        String baseUrl,
        String authType,
        String token,
        String username,
        String password,
        Boolean insecureTls
) {
}
