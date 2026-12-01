package com.dcc.argocd.service;

import com.dcc.argocd.client.ArgoCdClient;
import com.dcc.argocd.dto.ArgoCdApplicationDto;
import com.dcc.argocd.dto.ArgoCdConnectionDto;
import com.dcc.argocd.dto.ArgoCdSyncResultDto;
import com.dcc.argocd.dto.ArgoCdUpsertRequest;
import com.dcc.argocd.entity.ArgoCdConnectionEntity;
import com.dcc.argocd.repository.ArgoCdConnectionRepository;
import com.dcc.audit.service.AuditService;
import com.dcc.common.exception.ValidationException;
import com.dcc.environment.security.SecretCryptoService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ArgoCdServiceTest {

    @Mock private ArgoCdConnectionRepository repository;
    @Mock private ArgoCdClient argoCdClient;
    @Mock private AuditService auditService;

    @TempDir
    Path tempDir;

    private SecretCryptoService cryptoService;
    private ArgoCdService argoCdService;

    @BeforeEach
    void setUp() {
        cryptoService = new SecretCryptoService("", tempDir.resolve(".dcc-master.key").toString());
        argoCdService = new ArgoCdService(repository, cryptoService, argoCdClient, auditService);
    }

    @Test
    void createsConnectionListAppsAndSyncsWithAudit() {
        when(repository.existsByNameIgnoreCase("Dev ArgoCD")).thenReturn(false);
        when(repository.save(any(ArgoCdConnectionEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        ArgoCdConnectionDto dto = argoCdService.createConnection(new ArgoCdUpsertRequest(
                "Dev ArgoCD", "https://argocd.example.com", "argocd-jwt-token", true
        ));
        assertTrue(dto.hasToken());
        assertEquals("Dev ArgoCD", dto.name());

        ArgoCdConnectionEntity saved = new ArgoCdConnectionEntity();
        saved.setId(dto.id());
        saved.setName("Dev ArgoCD");
        saved.setBaseUrl("https://argocd.example.com");
        saved.setEncryptedToken(cryptoService.encrypt("argocd-jwt-token"));
        saved.setInsecureTls(true);

        when(repository.findById(dto.id())).thenReturn(Optional.of(saved));
        when(argoCdClient.listApplications("https://argocd.example.com", "argocd-jwt-token", true))
                .thenReturn(List.of(new ArgoCdApplicationDto(
                        "manage-wifi-be", "default", "manage-wifi",
                        "https://git.dnt.group/k8s/k8s-gitops.git", "apps/manage-wifi", "main",
                        "Synced", "Healthy", "abc1234", "Succeeded"
                )));
        when(argoCdClient.syncApplication(dto.id(), "https://argocd.example.com", "argocd-jwt-token", true, "manage-wifi-be"))
                .thenReturn(new ArgoCdSyncResultDto(dto.id(), "manage-wifi-be", true, "Synced"));

        List<ArgoCdApplicationDto> apps = argoCdService.listApplications(dto.id());
        assertEquals(1, apps.size());
        assertEquals("Synced", apps.get(0).syncStatus());

        ArgoCdSyncResultDto syncRes = argoCdService.syncApplication(dto.id(), "manage-wifi-be");
        assertTrue(syncRes.synced());
        verify(auditService).record(eq("ARGOCD_APP_SYNC"), eq("ARGOCD_APP"), eq("manage-wifi-be"), eq("SUCCESS"), anyString());

        assertThrows(ValidationException.class, () -> argoCdService.syncApplication(dto.id(), "../bad-app"));
    }
}
