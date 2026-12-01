package com.dcc.docker.dto;

public record DockerImageDto(
        String id,
        String shortId,
        String repository,
        String tag,
        long sizeBytes,
        String createdAt
) {
}
