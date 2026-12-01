package com.dcc.logs.dto;

public record LogLineDto(
        String timestamp,
        String stream,
        String message
) {
}
