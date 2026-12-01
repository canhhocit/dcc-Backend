package com.dcc.logs.controller;

import com.dcc.common.config.WebConfig;
import com.dcc.common.exception.GlobalExceptionHandler;
import com.dcc.logs.dto.ContainerLogsDto;
import com.dcc.logs.dto.LogLineDto;
import com.dcc.logs.service.ContainerLogService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(LogsController.class)
@Import({GlobalExceptionHandler.class, WebConfig.class})
class LogsControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ContainerLogService containerLogService;

    @Test
    void getContainerLogsReturnsParsedLines() throws Exception {
        when(containerLogService.getLogs("local", "web-1", 50, true)).thenReturn(new ContainerLogsDto(
                "web-1",
                50,
                false,
                List.of(new LogLineDto("2026-12-01T07:30:31Z", "stdout", "Started app"))
        ));

        mockMvc.perform(get("/api/v1/logs/containers/web-1")
                        .param("tail", "50")
                        .param("timestamps", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.containerId").value("web-1"))
                .andExpect(jsonPath("$.data.lines[0].stream").value("stdout"))
                .andExpect(jsonPath("$.data.lines[0].message").value("Started app"));
    }

    @Test
    void getContainerLogsRejectsSemicolonPathInjection() throws Exception {
        mockMvc.perform(get("/api/v1/logs/containers/bad;id"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
    }

    @Test
    void streamContainerLogsStartsAsyncSse() throws Exception {
        SseEmitter emitter = new SseEmitter(5000L);
        emitter.complete();
        when(containerLogService.streamLogs("local", "web-1", 100, true)).thenReturn(emitter);

        mockMvc.perform(get("/api/v1/logs/containers/web-1/stream")
                        .param("tail", "100")
                        .param("timestamps", "true")
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(request().asyncStarted())
                .andExpect(status().isOk());
    }
}
