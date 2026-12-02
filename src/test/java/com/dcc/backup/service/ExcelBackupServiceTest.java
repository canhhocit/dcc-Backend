package com.dcc.backup.service;

import com.dcc.argocd.repository.ArgoCdConnectionRepository;
import com.dcc.audit.service.AuditService;
import com.dcc.backup.dto.ExcelImportResultDto;
import com.dcc.cicd.entity.JenkinsConnectionEntity;
import com.dcc.cicd.repository.DeployMonitorRepository;
import com.dcc.cicd.repository.JenkinsConnectionRepository;
import com.dcc.cloud.entity.CloudConnectionEntity;
import com.dcc.cloud.repository.CloudConnectionRepository;
import com.dcc.environment.entity.RemoteEnvironmentEntity;
import com.dcc.environment.repository.RemoteEnvironmentRepository;
import com.dcc.environment.security.SecretCryptoService;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ExcelBackupServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void exportsSelectedScopesOnlyAndRoundTripsWithNewEncryptionKey() throws Exception {
        SecretCryptoService sourceCrypto = new SecretCryptoService("", tempDir.resolve("source").toString());
        RemoteEnvironmentRepository envRepo = mock(RemoteEnvironmentRepository.class);
        JenkinsConnectionRepository jenkinsRepo = mock(JenkinsConnectionRepository.class);
        DeployMonitorRepository monitorRepo = mock(DeployMonitorRepository.class);
        ArgoCdConnectionRepository argoRepo = mock(ArgoCdConnectionRepository.class);
        CloudConnectionRepository cloudRepo = mock(CloudConnectionRepository.class);
        AuditService audit = mock(AuditService.class);

        RemoteEnvironmentEntity server = new RemoteEnvironmentEntity();
        server.setId("env-1");
        server.setName("dc-app-01");
        server.setType("SSH_LINUX");
        server.setHost("192.168.131.20");
        server.setPort(22);
        server.setUsername("ubuntu");
        server.setAuthType("PASSWORD");
        server.setEncryptedSecret(sourceCrypto.encrypt("ssh-secret-123"));
        server.setDockerEnabled(false);

        CloudConnectionEntity cloud = new CloudConnectionEntity();
        cloud.setId("cloud-1");
        cloud.setName("Vercel Prod");
        cloud.setProvider("VERCEL");
        cloud.setLayer("FE");
        cloud.setBaseUrl("https://api.vercel.com");
        cloud.setApiTokenEncrypted(sourceCrypto.encrypt("vercel-token-xyz"));

        when(envRepo.findAll()).thenReturn(new java.util.ArrayList<>(List.of(server)));
        when(cloudRepo.findAll()).thenReturn(List.of(cloud));

        ExcelBackupService exportService = new ExcelBackupService(
                envRepo, jenkinsRepo, monitorRepo, argoRepo, cloudRepo, sourceCrypto, audit);

        byte[] xlsx = exportService.exportExcel(Set.of("SERVERS", "CLOUD"), true);
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            assertThat(wb.getSheet("Servers")).isNotNull();
            assertThat(wb.getSheet("CloudApps")).isNotNull();
            assertThat(wb.getSheet("Jenkins")).isNull();
            assertThat(wb.getSheet("ArgoCD")).isNull();
            assertThat(wb.getSheet("CloudApps").getRow(1).getCell(5).getStringCellValue())
                    .isEqualTo("vercel-token-xyz");
        }

        // Import onto a different machine with a different master key
        SecretCryptoService targetCrypto = new SecretCryptoService("", tempDir.resolve("target").toString());
        RemoteEnvironmentRepository targetEnvRepo = mock(RemoteEnvironmentRepository.class);
        JenkinsConnectionRepository targetJenkinsRepo = mock(JenkinsConnectionRepository.class);
        DeployMonitorRepository targetMonitorRepo = mock(DeployMonitorRepository.class);
        ArgoCdConnectionRepository targetArgoRepo = mock(ArgoCdConnectionRepository.class);
        CloudConnectionRepository targetCloudRepo = mock(CloudConnectionRepository.class);

        when(targetEnvRepo.findAll()).thenReturn(List.of());
        when(targetCloudRepo.findAll()).thenReturn(List.of());
        when(targetEnvRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(targetCloudRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        ExcelBackupService importService = new ExcelBackupService(
                targetEnvRepo, targetJenkinsRepo, targetMonitorRepo, targetArgoRepo, targetCloudRepo, targetCrypto, audit);
        ExcelImportResultDto result = importService.importExcel(new ByteArrayInputStream(xlsx), false);

        assertThat(result.imported()).isEqualTo(2);
        assertThat(result.skipped()).isZero();
        verify(targetEnvRepo).save(any(RemoteEnvironmentEntity.class));
        verify(targetCloudRepo).save(any(CloudConnectionEntity.class));
    }

    @Test
    void omitsSecretsWhenIncludeSecretsIsFalse() throws Exception {
        SecretCryptoService crypto = new SecretCryptoService("", tempDir.resolve("nosecret").toString());
        JenkinsConnectionRepository jenkinsRepo = mock(JenkinsConnectionRepository.class);
        JenkinsConnectionEntity jenkins = new JenkinsConnectionEntity();
        jenkins.setId("j-1");
        jenkins.setName("Jenkins Main");
        jenkins.setBaseUrl("https://jenkins.example.com");
        jenkins.setUsername("admin");
        jenkins.setEncryptedToken(crypto.encrypt("top-secret-token"));
        when(jenkinsRepo.findAll()).thenReturn(List.of(jenkins));

        ExcelBackupService service = new ExcelBackupService(
                mock(RemoteEnvironmentRepository.class),
                jenkinsRepo,
                mock(DeployMonitorRepository.class),
                mock(ArgoCdConnectionRepository.class),
                mock(CloudConnectionRepository.class),
                crypto,
                mock(AuditService.class));

        byte[] xlsx = service.exportExcel(Set.of("CICD"), false);
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            assertThat(wb.getSheet("Jenkins").getRow(1).getCell(3).getStringCellValue()).isEmpty();
        }
    }
}
