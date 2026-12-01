package com.dcc.cicd.dto;

public record JenkinsConsoleDto(
        String jobName,
        int buildNumber,
        String text,
        long nextStart,
        boolean moreData,
        boolean building,
        String result
) {
}
