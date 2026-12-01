package com.dcc.environment.dto;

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
        boolean hasSecret,
        boolean hasPassphrase,
        boolean isDefault,
        String createdAt,
        String updatedAt
) {
    public static final String LOCAL_ID = "local";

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
                false,
                false,
                true,
                null,
                null
        );
    }
}
