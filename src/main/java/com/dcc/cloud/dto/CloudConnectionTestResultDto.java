package com.dcc.cloud.dto;

public record CloudConnectionTestResultDto(boolean reachable, long latencyMs, String message) {
}
