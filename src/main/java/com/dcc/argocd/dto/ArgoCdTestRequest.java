package com.dcc.argocd.dto;

public record ArgoCdTestRequest(
        String connectionId,
        String baseUrl,
        String token,
        Boolean insecureTls
) {
}
