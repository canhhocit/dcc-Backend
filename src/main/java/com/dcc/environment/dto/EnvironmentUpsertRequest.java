package com.dcc.environment.dto;

import java.util.List;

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
        String jumpEnvId,
        List<String> pinnedServices,
        String healthCheckUrl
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
            Boolean dockerEnabled,
            String jumpEnvId
    ) {
        this(name, host, port, username, authType, keyPath, secret, passphrase,
                hostFingerprint, dockerEnabled, jumpEnvId, null, null);
    }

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
        this(name, host, port, username, authType, keyPath, secret, passphrase,
                hostFingerprint, dockerEnabled, null, null, null);
    }
}
