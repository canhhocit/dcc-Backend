package com.dcc.common;

import com.dcc.settings.dto.AppSettingsDto;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class CoreEndpointsIntegrationTest {

    @TempDir
    static Path tempDir;

    @DynamicPropertySource
    static void registerDatasource(DynamicPropertyRegistry registry) {
        Path dbFile = tempDir.resolve("nested").resolve("dcc-integration.db");
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + dbFile.toAbsolutePath());
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void systemHealthOverviewAndHistoryWork() throws Exception {
        mockMvc.perform(get("/api/v1/system/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.status").value("UP"))
                .andExpect(jsonPath("$.data.version").value("0.1.0"))
                .andExpect(jsonPath("$.data.uptimeSeconds").value(greaterThanOrEqualTo(0)));

        mockMvc.perform(get("/api/v1/system/overview"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.host.hostname").isNotEmpty())
                .andExpect(jsonPath("$.data.snapshot.memoryTotalBytes").value(greaterThan(0L), Long.class));

        mockMvc.perform(get("/api/v1/system/history").param("limit", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.length()").value(greaterThanOrEqualTo(1)));
    }

    @Test
    void settingsPersistAndRecordAuditLog() throws Exception {
        mockMvc.perform(get("/api/v1/settings"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.metricsIntervalSeconds").value(2))
                .andExpect(jsonPath("$.data.theme").value("dark"));

        AppSettingsDto updated = new AppSettingsDto(4, 90, 300, 20, "docker", "system");

        mockMvc.perform(put("/api/v1/settings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(updated)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.metricsIntervalSeconds").value(4))
                .andExpect(jsonPath("$.data.metricsHistorySize").value(90))
                .andExpect(jsonPath("$.data.theme").value("system"));

        mockMvc.perform(get("/api/v1/audit")
                        .param("page", "0")
                        .param("size", "10")
                        .param("action", "SETTINGS_UPDATE")
                        .param("status", "SUCCESS"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.totalElements").value(greaterThanOrEqualTo(1)))
                .andExpect(jsonPath("$.data.items[0].action").value("SETTINGS_UPDATE"))
                .andExpect(jsonPath("$.data.items[0].targetType").value("SETTINGS"));
    }

    @Test
    void settingsValidationRejectsInvalidValues() throws Exception {
        AppSettingsDto invalid = new AppSettingsDto(0, 5, 1, 1, "docker;rm", "invalid-theme");

        mockMvc.perform(put("/api/v1/settings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalid)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
    }

    @Test
    void integrationsEndpointIncludesLocalSystemAndRoadmap() throws Exception {
        mockMvc.perform(get("/api/v1/integrations"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data[*].id", hasItem("local-system")))
                .andExpect(jsonPath("$.data[*].id", hasItem("jenkins")))
                .andExpect(jsonPath("$.data[*].id", hasItem("argocd")));
    }

    @Test
    void semicolonInApiPathReturnsBadRequestValidationError() throws Exception {
        mockMvc.perform(get("/api/v1/docker/containers/invalid;rm"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
    }

    @Test
    void sqliteSchemaDoesNotPersistMetricsTables() {
        List<String> tables = jdbcTemplate.queryForList(
                "SELECT name FROM sqlite_master WHERE type='table'",
                String.class
        );
        assertThat(tables).contains("app_settings", "audit_logs");
        assertThat(tables).noneMatch(t -> t.toLowerCase().contains("metric"));
    }
}
