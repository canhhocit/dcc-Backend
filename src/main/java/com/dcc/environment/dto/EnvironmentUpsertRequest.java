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
        Boolean dockerEnabled,
        String jumpEnvId
) {
    public EnvironmentUpsertRequest(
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
        this(name, host, port, username, authType, keyPath, secret, passphrase, hostFingerprint, dockerEnabled, null);
    }
}
