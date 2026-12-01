package com.dcc.cicd.dto;

public record DeployMonitorUpsertRequest(
        String name,
        String jenkinsConnectionId,
        String jobName,
        String environmentId,
        String serviceName,
        String healthUrl
) {
}
