package com.dcc.cloud.dto;

public record CloudActionResultDto(String connectionId, String resourceId, boolean success, String message) {
}
