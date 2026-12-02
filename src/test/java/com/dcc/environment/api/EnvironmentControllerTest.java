package com.dcc.environment.api;

import com.dcc.common.exception.ValidationException;
import com.dcc.environment.dto.EnvironmentDeleteResultDto;
import com.dcc.environment.dto.EnvironmentDto;
import com.dcc.environment.dto.EnvironmentTestRequest;
import com.dcc.environment.dto.EnvironmentTestResultDto;
import com.dcc.environment.dto.EnvironmentUpsertRequest;
import com.dcc.environment.service.EnvironmentService;
import com.dcc.environment.service.RootServerHealthMonitorService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(EnvironmentController.class)
class EnvironmentControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockBean
    private EnvironmentService environmentService;

    @MockBean
    private RootServerHealthMonitorService rootServerHealthMonitorService;

    @Test
    void listsEnvironments() throws Exception {
        when(environmentService.listEnvironments()).thenReturn(List.of(EnvironmentDto.local()));

        mockMvc.perform(get("/api/v1/environments"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data[0].id").value("local"));
    }

    @Test
    void testsCreatesUpdatesAndDeletesEnvironment() throws Exception {
        when(environmentService.testConnection(any(EnvironmentTestRequest.class)))
                .thenReturn(new EnvironmentTestResultDto(
                        true, "vps", "Ubuntu 24.04", "6.8.0", true, "27.3.1", "SHA256:fp", 42, "Connected"
                ));

        mockMvc.perform(post("/api/v1/environments/test")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new EnvironmentTestRequest(
                                null, "203.0.113.10", 22, "ubuntu", "PASSWORD", null, "secret", null, null
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reachable").value(true))
                .andExpect(jsonPath("$.data.hostFingerprint").value("SHA256:fp"));

        EnvironmentDto created = new EnvironmentDto(
                "env-1", "Ubuntu VPS", "SSH_LINUX", "203.0.113.10", 22, "ubuntu",
                "PASSWORD", null, "SHA256:fp", true, null, true, false, false, "2026-12-01T00:00:00Z", "2026-12-01T00:00:00Z"
        );
        when(environmentService.createEnvironment(any(EnvironmentUpsertRequest.class))).thenReturn(created);
        when(environmentService.updateEnvironment(eq("env-1"), any(EnvironmentUpsertRequest.class))).thenReturn(created);
        when(environmentService.deleteEnvironment("env-1"))
                .thenReturn(new EnvironmentDeleteResultDto("env-1", true, "Deleted"));
        when(environmentService.deleteEnvironment("local"))
                .thenThrow(new ValidationException("The built-in local environment cannot be deleted"));

        mockMvc.perform(post("/api/v1/environments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new EnvironmentUpsertRequest(
                                "Ubuntu VPS", "203.0.113.10", 22, "ubuntu", "PASSWORD", null, "secret", null, "SHA256:fp", true
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.id").value("env-1"))
                .andExpect(jsonPath("$.data.hasSecret").value(true));

        mockMvc.perform(put("/api/v1/environments/env-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new EnvironmentUpsertRequest(
                                "Ubuntu VPS", "203.0.113.10", 22, "ubuntu", "PASSWORD", null, null, null, "SHA256:fp", true
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("Ubuntu VPS"));

        mockMvc.perform(delete("/api/v1/environments/env-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deleted").value(true));

        mockMvc.perform(delete("/api/v1/environments/local"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
    }
}
