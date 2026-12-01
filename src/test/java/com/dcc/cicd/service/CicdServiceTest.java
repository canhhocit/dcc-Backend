package com.dcc.cicd.service;

import com.dcc.audit.service.AuditService;
import com.dcc.cicd.client.JenkinsClient;
import com.dcc.cicd.dto.DeployMonitorStatusDto;
import com.dcc.cicd.dto.JenkinsBuildTriggerResultDto;
import com.dcc.cicd.dto.JenkinsConnectionDto;
import com.dcc.cicd.dto.JenkinsJobDto;
import com.dcc.cicd.dto.JenkinsUpsertRequest;
import com.dcc.cicd.entity.DeployMonitorEntity;
import com.dcc.cicd.entity.JenkinsConnectionEntity;
import com.dcc.cicd.repository.DeployMonitorRepository;
import com.dcc.cicd.repository.JenkinsConnectionRepository;
import com.dcc.environment.security.SecretCryptoService;
import com.dcc.environment.service.EnvironmentService;
import com.dcc.vm.dto.VmServiceDetailDto;
import com.dcc.vm.service.VmServiceManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CicdServiceTest {

    @Mock private JenkinsConnectionRepository jenkinsRepo;
    @Mock private DeployMonitorRepository monitorRepo;
    @Mock private JenkinsClient jenkinsClient;
    @Mock private EnvironmentService environmentService;
    @Mock private VmServiceManager vmServiceManager;
    @Mock private AuditService auditService;

    @TempDir
    Path tempDir;

    private SecretCryptoService cryptoService;
    private CicdService cicdService;

    @BeforeEach
    void setUp() {
        cryptoService = new SecretCryptoService("", tempDir.resolve(".dcc-master.key").toString());
        cicdService = new CicdService(
                jenkinsRepo, monitorRepo, cryptoService, jenkinsClient, environmentService, vmServiceManager, auditService
        );
    }

    @Test
    void createsJenkinsConnectionWithEncryptedTokenAndTriggersBuild() {
        when(jenkinsRepo.existsByNameIgnoreCase("Jenkins .46")).thenReturn(false);
        when(jenkinsRepo.save(any(JenkinsConnectionEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        JenkinsConnectionDto dto = cicdService.createJenkinsConnection(new JenkinsUpsertRequest(
                "Jenkins .46", "http://118.70.117.152:8080", "admin", "secret-api-token", false
        ));
        assertTrue(dto.hasToken());
        assertEquals("Jenkins .46", dto.name());

        JenkinsConnectionEntity saved = new JenkinsConnectionEntity();
        saved.setId(dto.id());
        saved.setName("Jenkins .46");
        saved.setBaseUrl("http://118.70.117.152:8080");
        saved.setUsername("admin");
        saved.setEncryptedToken(cryptoService.encrypt("secret-api-token"));
        saved.setInsecureTls(false);

        when(jenkinsRepo.findById(dto.id())).thenReturn(Optional.of(saved));
        when(jenkinsClient.triggerBuild(eq(dto.id()), eq("http://118.70.117.152:8080"),
                eq("admin"), eq("secret-api-token"), eq(false), eq("manage-wifi-be")))
                .thenReturn(new JenkinsBuildTriggerResultDto(dto.id(), "manage-wifi-be", true, "http://queue/1", "Queued"));

        JenkinsBuildTriggerResultDto triggerRes = cicdService.triggerBuild(dto.id(), "manage-wifi-be");
        assertTrue(triggerRes.triggered());
        verify(auditService).record(eq("JENKINS_BUILD_TRIGGER"), eq("JENKINS_JOB"), eq("manage-wifi-be"), eq("SUCCESS"), anyString());
    }

    @Test
    void verifiesDeployMonitorAcrossJenkinsVmServiceAndHealthUrl() {
        JenkinsConnectionEntity conn = new JenkinsConnectionEntity();
        conn.setId("j-1");
        conn.setName("Jenkins");
        conn.setBaseUrl("http://192.168.1.46:8080");
        conn.setUsername("admin");
        conn.setEncryptedToken(cryptoService.encrypt("tok"));

        DeployMonitorEntity mon = new DeployMonitorEntity();
        mon.setId("m-1");
        mon.setName("DCDR Backend");
        mon.setJenkinsConnectionId("j-1");
        mon.setJobName("manage-wifi-be");
        mon.setEnvironmentId("env-dc-app-01");
        mon.setServiceName("wifi-backend.service");
        mon.setHealthUrl("https://wifi-haiphong-uat.duckdns.org/api/portal/init");

        when(monitorRepo.findById("m-1")).thenReturn(Optional.of(mon));
        when(jenkinsRepo.findById("j-1")).thenReturn(Optional.of(conn));
        when(jenkinsClient.getJob(anyString(), anyString(), anyString(), anyBoolean(), eq("manage-wifi-be")))
                .thenReturn(new JenkinsJobDto("manage-wifi-be", "", "blue", true, false, 87, "SUCCESS", false, 1000L, 5000L, ""));
        when(vmServiceManager.getServiceDetail("env-dc-app-01", "wifi-backend.service"))
                .thenReturn(new VmServiceDetailDto("wifi-backend.service", "active", "running", 123L, 1024L, "now", "", ""));
        when(jenkinsClient.probeHttpHealth("https://wifi-haiphong-uat.duckdns.org/api/portal/init"))
                .thenReturn(new JenkinsClient.HealthProbeResult(true, 200, true, 45L, "{\"status\":\"UP\"}"));

        DeployMonitorStatusDto status = cicdService.getMonitorStatus("m-1");
        assertEquals("HEALTHY", status.overallStatus());
        assertEquals(87, status.lastBuildNumber());
        assertEquals("active", status.serviceActiveState());
        assertTrue(status.healthHealthy());
    }
}
