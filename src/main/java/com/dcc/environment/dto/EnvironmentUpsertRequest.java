package com.dcc.environment.dto;

public record EnvironmentUpsertRequest(
        String name,
        String host,
        Integer port,
        String username,
        String authType,
        String keyPath,
        String secret,
        String passphrase,
        String hostFingerprint,
        Boolean dockerEnabled
) {
}
