package com.dcc.audit;

import com.dcc.audit.dto.AuditPageDto;
import com.dcc.audit.service.AuditService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class AuditServiceIntegrationTest {

    @TempDir
    static Path tempDir;

    @DynamicPropertySource
    static void registerDatasource(DynamicPropertyRegistry registry) {
        Path dbFile = tempDir.resolve("audit-test.db");
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + dbFile.toAbsolutePath());
    }

    @Autowired
    private AuditService auditService;

    @Test
    void recordsAndFiltersAuditLogsWithPagination() {
        auditService.record("CONTAINER_START", "CONTAINER", "web-1", "SUCCESS", "Started container");
        auditService.record("CONTAINER_STOP", "CONTAINER", "web-1", "FAILED", "Stop timed out");
        auditService.record("IMAGE_PULL", "IMAGE", "nginx:alpine", "SUCCESS", "Pulled image");

        AuditPageDto all = auditService.query(0, 2, null, null);
        assertThat(all.items()).hasSize(2);
        assertThat(all.totalElements()).isGreaterThanOrEqualTo(3);

        AuditPageDto filtered = auditService.query(0, 10, "CONTAINER_STOP", "FAILED");
        assertThat(filtered.items()).hasSize(1);
        assertThat(filtered.items().get(0).targetId()).isEqualTo("web-1");
        assertThat(filtered.items().get(0).status()).isEqualTo("FAILED");
    }
}
