package com.dcc.logs.dto;

public record LogStreamStatusDto(
        boolean connected,
        String message
) {
}
