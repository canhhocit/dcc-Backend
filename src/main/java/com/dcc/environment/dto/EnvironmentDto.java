package com.dcc.environment.dto;

import java.util.List;

public record EnvironmentDto(
        String id,
        String name,
        String type,
        String host,
        Integer port,
        String username,
        String authType,
        String keyPath,
        String hostFingerprint,
        boolean dockerEnabled,
        String jumpEnvId,
        List<String> pinnedServices,
        String healthCheckUrl,
        boolean hasSecret,
        boolean hasPassphrase,
        boolean isDefault,
        String createdAt,
        String updatedAt
) {
    public static final String LOCAL_ID = "local";

    public EnvironmentDto(
            String id,
            String name,
            String type,
            String host,
            Integer port,
            String username,
            String authType,
            String keyPath,
            String hostFingerprint,
            boolean dockerEnabled,
            String jumpEnvId,
            boolean hasSecret,
            boolean hasPassphrase,
            boolean isDefault,
            String createdAt,
            String updatedAt
    ) {
        this(id, name, type, host, port, username, authType, keyPath, hostFingerprint,
                dockerEnabled, jumpEnvId, List.of(), null, hasSecret, hasPassphrase, isDefault, createdAt, updatedAt);
    }

    public static EnvironmentDto local() {
        return new EnvironmentDto(
                LOCAL_ID,
                "Local Machine",
                "LOCAL",
                "127.0.0.1",
                null,
                null,
                "NONE",
                null,
                null,
                true,
                null,
                List.of(),
                null,
                false,
                false,
                true,
                null,
                null
        );
    }
}
