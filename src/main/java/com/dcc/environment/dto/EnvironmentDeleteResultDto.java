package com.dcc.environment.dto;

public record EnvironmentDeleteResultDto(
        String id,
        boolean deleted,
        String message
) {
}
