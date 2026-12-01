package com.dcc.environment.service;

import com.dcc.audit.service.AuditService;
import com.dcc.common.exception.SshOperationException;
import com.dcc.common.exception.ValidationException;
import com.dcc.environment.dto.DiscoveredVmDto;
import com.dcc.environment.dto.EnvironmentDeleteResultDto;
import com.dcc.environment.dto.EnvironmentDto;
import com.dcc.environment.dto.EnvironmentTestRequest;
import com.dcc.environment.dto.EnvironmentTestResultDto;
import com.dcc.environment.dto.EnvironmentUpsertRequest;
import com.dcc.environment.entity.RemoteEnvironmentEntity;
import com.dcc.environment.repository.RemoteEnvironmentRepository;
import com.dcc.environment.security.SecretCryptoService;
import com.dcc.environment.ssh.SshClientService;
import com.dcc.environment.ssh.SshCommandResult;
import com.dcc.environment.ssh.SshConnectionSpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class EnvironmentServiceTest {

    @Mock
    private RemoteEnvironmentRepository repository;

    @Mock
    private SshClientService sshClientService;

    @Mock
    private AuditService auditService;

    @Mock
    private ApplicationEventPublisher eventPublisher;

    @TempDir
    Path tempDir;

    private SecretCryptoService cryptoService;
    private EnvironmentService environmentService;

    @BeforeEach
    void setUp() {
        cryptoService = new SecretCryptoService("", tempDir.resolve(".dcc-master.key").toString());
        environmentService = new EnvironmentService(
                repository, cryptoService, sshClientService, auditService, eventPublisher, 15
        );
    }

    @Test
    void createEnvironmentEncryptsSecretAndRecordsAudit() {
        when(repository.existsByNameIgnoreCase("Ubuntu VPS")).thenReturn(false);
        when(repository.save(any(RemoteEnvironmentEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        EnvironmentDto dto = environmentService.createEnvironment(new EnvironmentUpsertRequest(
                "Ubuntu VPS",
                "203.0.113.10",
                2222,
                "ubuntu",
                "PASSWORD",
                null,
                "my-plain-password",
                null,
                "SHA256:fp123",
                true
        ));

        assertEquals("Ubuntu VPS", dto.name());
        assertEquals("203.0.113.10", dto.host());
        assertEquals(2222, dto.port());
        assertTrue(dto.hasSecret());
        assertFalse(dto.hasPassphrase());

        ArgumentCaptor<RemoteEnvironmentEntity> captor = ArgumentCaptor.forClass(RemoteEnvironmentEntity.class);
        verify(repository).save(captor.capture());
        String storedEncrypted = captor.getValue().getEncryptedSecret();
        assertNotEquals("my-plain-password", storedEncrypted);
        assertTrue(storedEncrypted.startsWith("v1:"));
        assertEquals("my-plain-password", cryptoService.decrypt(storedEncrypted));

        verify(auditService).record(eq("ENVIRONMENT_CREATE"), eq("ENVIRONMENT"), eq(dto.id()), eq("SUCCESS"), anyString());
    }

    @Test
    void listEnvironmentsAlwaysIncludesLocalFirst() {
        RemoteEnvironmentEntity entity = new RemoteEnvironmentEntity();
        entity.setId("env-1");
        entity.setName("Prod Ubuntu");
        entity.setType("SSH_LINUX");
        entity.setHost("198.51.100.20");
        entity.setPort(22);
        entity.setUsername("deploy");
        entity.setAuthType("KEY_PATH");
        entity.setKeyPath("C:/keys/id_ed25519");
        entity.setDockerEnabled(true);
        when(repository.findAllByOrderByNameAsc()).thenReturn(List.of(entity));

        List<EnvironmentDto> list = environmentService.listEnvironments();
        assertEquals(2, list.size());
        assertEquals("local", list.get(0).id());
        assertEquals("LOCAL", list.get(0).type());
        assertEquals("env-1", list.get(1).id());
    }

    @Test
    void testConnectionReturnsHostDetailsAndHandlesFailuresGracefully() {
        when(sshClientService.exec(any(SshConnectionSpec.class), anyString(), any(Duration.class)))
                .thenReturn(new SshCommandResult(
                        0,
                        "HOSTNAME=vps-01\nOS_NAME=Ubuntu 24.04.1 LTS\nKERNEL=6.8.0-45-generic\nDOCKER_VERSION=27.3.1\n",
                        "",
                        false,
                        false,
                        "SHA256:serverFp"
                ));

        EnvironmentTestResultDto ok = environmentService.testConnection(new EnvironmentTestRequest(
                null, "203.0.113.10", 22, "ubuntu", "PASSWORD", null, "secret", null, null
        ));
        assertTrue(ok.reachable());
        assertEquals("vps-01", ok.hostname());
        assertEquals("Ubuntu 24.04.1 LTS", ok.osName());
        assertTrue(ok.dockerAvailable());
        assertEquals("27.3.1", ok.dockerVersion());
        assertEquals("SHA256:serverFp", ok.hostFingerprint());

        when(sshClientService.exec(any(SshConnectionSpec.class), anyString(), any(Duration.class)))
                .thenThrow(new SshOperationException("SSH_CONNECTION_FAILED", "Connection refused"));

        EnvironmentTestResultDto fail = environmentService.testConnection(new EnvironmentTestRequest(
                null, "203.0.113.10", 22, "ubuntu", "PASSWORD", null, "secret", null, null
        ));
        assertFalse(fail.reachable());
        assertEquals("Connection refused", fail.message());
    }

    @Test
    void deleteLocalIsRejectedAndDeleteRemotePublishesEvent() {
        assertThrows(ValidationException.class, () -> environmentService.deleteEnvironment("local"));

        RemoteEnvironmentEntity entity = new RemoteEnvironmentEntity();
        entity.setId("env-1");
        entity.setName("Ubuntu VPS");
        when(repository.findById("env-1")).thenReturn(Optional.of(entity));

        EnvironmentDeleteResultDto res = environmentService.deleteEnvironment("env-1");
        assertTrue(res.deleted());
        verify(repository).delete(entity);
        verify(auditService).record(eq("ENVIRONMENT_DELETE"), eq("ENVIRONMENT"), eq("env-1"), eq("SUCCESS"), anyString());
    }

    @Test
    void parsesDiscoveredKvmAndLxcVms() {
        RemoteEnvironmentEntity existingVm = new RemoteEnvironmentEntity();
        existingVm.setId("vm-1");
        existingVm.setName("dc-app-01");
        existingVm.setHost("192.168.131.20");
        existingVm.setJumpEnvId("host-1");

        String kvmOut = """
                ===PROVIDER===KVM/libvirt
                dc-app-01|running|192.168.131.20
                dc-lb-01|running|192.168.130.10
                dc-db-01|shut off|
                """;
        List<DiscoveredVmDto> vms = EnvironmentService.parseDiscoveredVms(kvmOut, "host-1", List.of(existingVm));
        assertEquals(3, vms.size());
        assertTrue(vms.get(0).alreadyAdded());
        assertEquals("vm-1", vms.get(0).existingEnvId());
        assertFalse(vms.get(1).alreadyAdded());
        assertEquals("192.168.130.10", vms.get(1).ipAddress());
        assertEquals("KVM/libvirt", vms.get(1).provider());
    }
}
