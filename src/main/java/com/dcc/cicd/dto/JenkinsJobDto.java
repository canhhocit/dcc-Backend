package com.dcc.cicd.dto;

public record JenkinsJobDto(
        String name,
        String url,
        String color,
        boolean buildable,
        boolean inQueue,
        Integer lastBuildNumber,
        String lastBuildResult,
        boolean lastBuildBuilding,
        Long lastBuildTimestamp,
        Long lastBuildDurationMs,
        String lastBuildUrl
) {
}
