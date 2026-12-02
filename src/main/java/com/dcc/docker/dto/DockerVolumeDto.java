package com.dcc.docker.dto;

public record DockerVolumeDto(
        String name,
        String driver,
        String mountpoint,
        String scope
) {
}
