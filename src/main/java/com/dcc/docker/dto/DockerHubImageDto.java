package com.dcc.docker.dto;

public record DockerHubImageDto(
        String name,
        String description,
        int starCount,
        boolean official,
        boolean automated
) {
}
