package com.dcc.argocd.dto;

public record ArgoCdUpsertRequest(
        String name,
        String baseUrl,
        String token,
        Boolean insecureTls
) {
}
