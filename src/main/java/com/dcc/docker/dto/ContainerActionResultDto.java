package com.dcc.docker.dto;

public record ContainerActionResultDto(
        String containerId,
        String action,
        boolean success,
        String message
) {
}
