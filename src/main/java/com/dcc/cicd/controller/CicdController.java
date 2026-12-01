package com.dcc.cicd.controller;

import com.dcc.cicd.dto.DeployMonitorDto;
import com.dcc.cicd.dto.DeployMonitorStatusDto;
import com.dcc.cicd.dto.DeployMonitorUpsertRequest;
import com.dcc.cicd.dto.JenkinsBuildTriggerResultDto;
import com.dcc.cicd.dto.JenkinsConnectionDto;
import com.dcc.cicd.dto.JenkinsConsoleDto;
import com.dcc.cicd.dto.JenkinsJobDto;
import com.dcc.cicd.dto.JenkinsTestRequest;
import com.dcc.cicd.dto.JenkinsTestResultDto;
import com.dcc.cicd.dto.JenkinsUpsertRequest;
import com.dcc.cicd.service.CicdService;
import com.dcc.common.api.ApiResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/cicd")
public class CicdController {

    private final CicdService cicdService;

    public CicdController(CicdService cicdService) {
        this.cicdService = cicdService;
    }

    @GetMapping("/jenkins")
    public ApiResponse<List<JenkinsConnectionDto>> listJenkins() {
        return ApiResponse.ok(cicdService.listJenkinsConnections());
    }

    @PostMapping("/jenkins/test")
    public ApiResponse<JenkinsTestResultDto> testJenkins(@RequestBody JenkinsTestRequest request) {
        return ApiResponse.ok(cicdService.testJenkinsConnection(request));
    }

    @PostMapping("/jenkins")
    public ResponseEntity<ApiResponse<JenkinsConnectionDto>> createJenkins(@RequestBody JenkinsUpsertRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok(cicdService.createJenkinsConnection(request)));
    }

    @PutMapping("/jenkins/{id}")
    public ApiResponse<JenkinsConnectionDto> updateJenkins(
            @PathVariable("id") String id,
            @RequestBody JenkinsUpsertRequest request
    ) {
        return ApiResponse.ok(cicdService.updateJenkinsConnection(id, request));
    }

    @DeleteMapping("/jenkins/{id}")
    public ApiResponse<Map<String, Object>> deleteJenkins(@PathVariable("id") String id) {
        return ApiResponse.ok(cicdService.deleteJenkinsConnection(id));
    }

    @GetMapping("/jenkins/{id}/jobs")
    public ApiResponse<List<JenkinsJobDto>> listJobs(@PathVariable("id") String id) {
        return ApiResponse.ok(cicdService.listJobs(id));
    }

    @GetMapping("/jenkins/{id}/builds/{number}/console")
    public ApiResponse<JenkinsConsoleDto> getBuildConsole(
            @PathVariable("id") String id,
            @PathVariable("number") int number,
            @RequestParam("job") String jobName,
            @RequestParam(name = "start", defaultValue = "0") long start
    ) {
        return ApiResponse.ok(cicdService.getBuildConsole(id, jobName, number, start));
    }

    @PostMapping("/jenkins/{id}/build")
    public ApiResponse<JenkinsBuildTriggerResultDto> triggerBuild(
            @PathVariable("id") String id,
            @RequestParam("job") String jobName
    ) {
        return ApiResponse.ok(cicdService.triggerBuild(id, jobName));
    }

    @GetMapping("/monitors")
    public ApiResponse<List<DeployMonitorDto>> listMonitors() {
        return ApiResponse.ok(cicdService.listMonitors());
    }

    @PostMapping("/monitors")
    public ResponseEntity<ApiResponse<DeployMonitorDto>> createMonitor(@RequestBody DeployMonitorUpsertRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok(cicdService.createMonitor(request)));
    }

    @DeleteMapping("/monitors/{id}")
    public ApiResponse<Map<String, Object>> deleteMonitor(@PathVariable("id") String id) {
        return ApiResponse.ok(cicdService.deleteMonitor(id));
    }

    @GetMapping("/monitors/{id}/status")
    public ApiResponse<DeployMonitorStatusDto> getMonitorStatus(@PathVariable("id") String id) {
        return ApiResponse.ok(cicdService.getMonitorStatus(id));
    }
}
