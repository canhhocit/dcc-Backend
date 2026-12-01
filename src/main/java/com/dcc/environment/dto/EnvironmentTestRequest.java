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
        String hostFingerprint,
        String jumpEnvId
) {
    public EnvironmentTestRequest(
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
        this(environmentId, host, port, username, authType, keyPath, secret, passphrase, hostFingerprint, null);
    }
}
