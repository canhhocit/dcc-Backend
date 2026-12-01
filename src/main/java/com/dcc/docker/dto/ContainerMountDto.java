package com.dcc.docker.dto;

public record ContainerMountDto(
        String type,
        String source,
        String destination,
        boolean rw
) {
}
