package com.dcc.environment.dto;

public record EnvironmentTestRequest(
        String environmentId,
        String host,
        Integer port,
        String username,
        String authType,
        String keyPath,
        String secret,
        String passphrase,
        String hostFingerprint
) {
}
