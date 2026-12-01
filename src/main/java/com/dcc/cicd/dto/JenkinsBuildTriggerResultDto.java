package com.dcc.cicd.dto;

public record JenkinsBuildTriggerResultDto(
        String connectionId,
        String jobName,
        boolean triggered,
        String queueLocation,
        String message
) {
}
