package com.dcc.docker.dto;

public record ImageRemoveResultDto(
        String imageId,
        boolean removed,
        String message
) {
}
