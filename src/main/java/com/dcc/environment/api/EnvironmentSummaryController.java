package com.dcc.environment.api;

import com.dcc.cicd.client.JenkinsClient;
import com.dcc.common.api.ApiResponse;
import com.dcc.environment.dto.EnvironmentSummaryDto;
import com.dcc.environment.service.EnvironmentService;
import com.dcc.environment.service.ResolvedRemoteEnvironment;
import com.dcc.vm.dto.VmServiceDetailDto;
import com.dcc.vm.service.VmServiceManager;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;

@RestController
@RequestMapping("/api/v1/environments")
public class EnvironmentSummaryController {

    private final EnvironmentService environmentService;
    private final VmServiceManager vmServiceManager;
    private final JenkinsClient httpProber;

    public EnvironmentSummaryController(
            EnvironmentService environmentService,
            VmServiceManager vmServiceManager,
            JenkinsClient httpProber
    ) {
        this.environmentService = environmentService;
        this.vmServiceManager = vmServiceManager;
        this.httpProber = httpProber;
    }

    @GetMapping("/{id}/summary")
    public ApiResponse<EnvironmentSummaryDto> getSummary(@PathVariable("id") String id) {
        if (environmentService.isLocal(id)) {
            return ApiResponse.ok(new EnvironmentSummaryDto("local", List.of(), false, null, null, false, 0L, null));
        }
        ResolvedRemoteEnvironment env = environmentService.resolveRemoteEnvironment(id);
        List<VmServiceDetailDto> details = new ArrayList<>();
        String pinnedRaw = env.entity().getPinnedServices();
        if (pinnedRaw != null && !pinnedRaw.isBlank()) {
            for (String rawUnit : pinnedRaw.split(",")) {
                String unit = rawUnit.trim();
                if (unit.isEmpty()) continue;
                try {
                    details.add(vmServiceManager.getServiceDetail(env.id(), unit));
                } catch (Exception ex) {
                    details.add(new VmServiceDetailDto(unit, "unreachable", "unknown", 0L, null, null, null, ex.getMessage()));
                }
            }
        }
        String healthUrl = env.entity().getHealthCheckUrl();
        JenkinsClient.HealthProbeResult probe = httpProber.probeHttpHealth(healthUrl);
        return ApiResponse.ok(new EnvironmentSummaryDto(
                env.id(),
                details,
                probe.checked(),
                healthUrl,
                probe.statusCode(),
                probe.healthy(),
                probe.latencyMs(),
                probe.bodySnippet()
        ));
    }
}
