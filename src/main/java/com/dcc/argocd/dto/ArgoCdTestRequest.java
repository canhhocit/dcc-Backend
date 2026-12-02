package com.dcc.argocd.dto;

public record ArgoCdTestRequest(
        String connectionId,
        String baseUrl,
        String authType,
        String token,
        String username,
        String password,
        Boolean insecureTls
) {
}
