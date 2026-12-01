package com.dcc.cicd.client;

import com.dcc.cicd.dto.JenkinsBuildTriggerResultDto;
import com.dcc.cicd.dto.JenkinsConsoleDto;
import com.dcc.cicd.dto.JenkinsJobDto;
import com.dcc.cicd.dto.JenkinsTestResultDto;

import java.util.List;

public interface JenkinsClient {

    JenkinsTestResultDto testConnection(String baseUrl, String username, String apiToken, boolean insecureTls);

    List<JenkinsJobDto> listJobs(String baseUrl, String username, String apiToken, boolean insecureTls);

    JenkinsJobDto getJob(String baseUrl, String username, String apiToken, boolean insecureTls, String jobName);

    JenkinsConsoleDto getBuildConsole(
            String baseUrl,
            String username,
            String apiToken,
            boolean insecureTls,
            String jobName,
            int buildNumber,
            long startOffset
    );

    JenkinsBuildTriggerResultDto triggerBuild(
            String connectionId,
            String baseUrl,
            String username,
            String apiToken,
            boolean insecureTls,
            String jobName
    );

    HealthProbeResult probeHttpHealth(String healthUrl);

    record HealthProbeResult(
            boolean checked,
            Integer statusCode,
            boolean healthy,
            long latencyMs,
            String bodySnippet
    ) {
    }
}
