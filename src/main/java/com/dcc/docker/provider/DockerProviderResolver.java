package com.dcc.docker.provider;

/**
 * Resolves the {@link DockerProvider} that should serve a request for a given environment.
 * {@code "local"} (or blank) always maps to the local Docker CLI provider.
 */
public interface DockerProviderResolver {

    String LOCAL_ENV_ID = "local";

    DockerProvider resolve(String envId);

    static boolean isLocal(String envId) {
        return envId == null || envId.isBlank() || LOCAL_ENV_ID.equalsIgnoreCase(envId.trim());
    }
}
