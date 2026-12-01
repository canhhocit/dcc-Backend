package com.dcc.cicd.dto;

public record DeployMonitorDto(
        String id,
        String name,
        String jenkinsConnectionId,
        String jobName,
        String environmentId,
        String serviceName,
        String healthUrl,
        String createdAt,
        String updatedAt
) {
}
