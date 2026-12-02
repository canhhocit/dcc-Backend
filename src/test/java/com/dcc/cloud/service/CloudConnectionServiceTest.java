package com.dcc.cloud.service;

import com.dcc.audit.service.AuditService;
import com.dcc.cloud.client.CloudProviderClient;
import com.dcc.cloud.dto.CloudConnectionDto;
import com.dcc.cloud.dto.CloudConnectionUpsertRequest;
import com.dcc.cloud.entity.CloudConnectionEntity;
import com.dcc.cloud.repository.CloudConnectionRepository;
import com.dcc.common.exception.ValidationException;
import com.dcc.environment.security.SecretCryptoService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.file.Path;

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
class CloudConnectionServiceTest {

    @Mock private CloudConnectionRepository repository;
    @Mock private CloudProviderClient providerClient;
    @Mock private AuditService auditService;

    @TempDir
    Path tempDir;

    private SecretCryptoService cryptoService;
    private CloudConnectionService service;

    @BeforeEach
    void setUp() {
        cryptoService = new SecretCryptoService("", tempDir.resolve(".dcc-master.key").toString());
        service = new CloudConnectionService(repository, cryptoService, providerClient, auditService);
    }

    @Test
    void encryptsTokenAndReturnsOnlyHasTokenFlag() {
        when(repository.existsByNameIgnoreCase("Web Production")).thenReturn(false);
        when(repository.save(any(CloudConnectionEntity.class))).thenAnswer(invocation -> invocation.getArgument(0));

        CloudConnectionDto dto = service.createConnection(new CloudConnectionUpsertRequest(
                "Web Production", "vercel", null, null, "team_123", "vercel-secret-token", null
        ));

        assertEquals("FE", dto.layer());
        assertEquals("https://api.vercel.com", dto.baseUrl());
        assertTrue(dto.hasToken());
        assertFalse(dto.toString().contains("vercel-secret-token"));
        verify(repository).save(any(CloudConnectionEntity.class));
        verify(auditService).record(eq("CLOUD_CONNECTION_CREATE"), eq("CLOUD_CONNECTION"),
                anyString(), eq("SUCCESS"), anyString());
    }

    @Test
    void rejectsUntrustedProviderBaseUrl() {
        assertThrows(ValidationException.class, () -> service.createConnection(new CloudConnectionUpsertRequest(
                "Unsafe", "VERCEL", "FE", "https://127.0.0.1", null, "secret", null
        )));
    }

    @Test
    void allowsPublicHttpsProviderBaseUrlOverrides() {
        when(repository.existsByNameIgnoreCase("Custom Vercel API")).thenReturn(false);
        when(repository.save(any(CloudConnectionEntity.class))).thenAnswer(invocation -> invocation.getArgument(0));

        CloudConnectionDto dto = service.createConnection(new CloudConnectionUpsertRequest(
                "Custom Vercel API", "VERCEL", "FE", "https://api.example.com/custom", null, "token", null
        ));

        assertEquals("https://api.example.com/custom", dto.baseUrl());
    }

    @Test
    void doesNotStoreTokenInPlainText() {
        when(repository.existsByNameIgnoreCase("Database")).thenReturn(false);
        when(repository.save(any(CloudConnectionEntity.class))).thenAnswer(invocation -> invocation.getArgument(0));

        service.createConnection(new CloudConnectionUpsertRequest(
                "Database", "NEON", "DB", null, null, "neon-secret-token", null
        ));

        org.mockito.ArgumentCaptor<CloudConnectionEntity> captor =
                org.mockito.ArgumentCaptor.forClass(CloudConnectionEntity.class);
        verify(repository).save(captor.capture());
        assertNotEquals("neon-secret-token", captor.getValue().getApiTokenEncrypted());
        assertEquals("neon-secret-token", cryptoService.decrypt(captor.getValue().getApiTokenEncrypted()));
    }
}
