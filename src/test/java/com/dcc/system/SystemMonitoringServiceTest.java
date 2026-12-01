package com.dcc.system;

import com.dcc.settings.dto.AppSettingsDto;
import com.dcc.settings.event.SettingsUpdatedEvent;
import com.dcc.settings.service.SettingsService;
import com.dcc.system.dto.DiskMetricsDto;
import com.dcc.system.dto.HostInfoDto;
import com.dcc.system.dto.SystemHealthDto;
import com.dcc.system.dto.SystemMetricsSnapshot;
import com.dcc.system.dto.SystemOverviewDto;
import com.dcc.system.provider.SystemMetricsProvider;
import com.dcc.system.service.SystemMonitoringService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SystemMonitoringServiceTest {

    @Mock
    private SystemMetricsProvider metricsProvider;

    @Mock
    private SettingsService settingsService;

    private SystemMonitoringService service;

    @BeforeEach
    void setUp() {
        when(settingsService.getSettings()).thenReturn(AppSettingsDto.defaults());
        service = new SystemMonitoringService(metricsProvider, settingsService, "0.1.0", false, 60, 300, 0L);
        service.init();
    }

    @AfterEach
    void tearDown() {
        service.shutdown();
    }

    private SystemMetricsSnapshot sampleSnapshot(double cpu) {
        return new SystemMetricsSnapshot(
                Instant.now(),
                cpu,
                4_000_000_000L,
                16_000_000_000L,
                25.0,
                100_000_000_000L,
                500_000_000_000L,
                20.0,
                1200.5,
                640.25,
                List.of(new DiskMetricsDto("Local Disk", "C:\\", 500_000_000_000L, 100_000_000_000L, 20.0))
        );
    }

    @Test
    void healthReturnsUpAndVersion() {
        SystemHealthDto health = service.getHealth();
        assertThat(health.status()).isEqualTo("UP");
        assertThat(health.version()).isEqualTo("0.1.0");
        assertThat(health.uptimeSeconds()).isGreaterThanOrEqualTo(0);
        assertThat(health.timestamp()).isNotNull();
    }

    @Test
    void overviewAndHistoryUseProviderAndRingBuffer() {
        HostInfoDto host = new HostInfoDto("dev-box", "Windows", "11", "amd64", "Intel Core", 8, 16, 3600L);
        when(metricsProvider.getHostInfo()).thenReturn(host);
        when(metricsProvider.captureSnapshot()).thenReturn(sampleSnapshot(12.5), sampleSnapshot(24.0));

        SystemOverviewDto overview = service.getOverview();
        assertThat(overview.host().hostname()).isEqualTo("dev-box");
        assertThat(overview.snapshot().cpuUsagePercent()).isEqualTo(12.5);

        service.sampleAndBroadcast();
        List<SystemMetricsSnapshot> history = service.getHistory(10);
        assertThat(history).hasSize(2);
        assertThat(history.get(1).cpuUsagePercent()).isEqualTo(24.0);
    }

    @Test
    void sseSubscriptionRegistersAndCleansUpOnShutdown() {
        when(metricsProvider.captureSnapshot()).thenReturn(sampleSnapshot(18.0));
        service.sampleNow();

        SseEmitter emitter = service.subscribeMetrics();
        assertThat(emitter).isNotNull();
        assertThat(service.getActiveSubscriberCount()).isEqualTo(1);

        service.shutdown();
        assertThat(service.getActiveSubscriberCount()).isZero();
    }

    @Test
    void settingsUpdatedEventResizesHistoryCapacity() {
        when(metricsProvider.captureSnapshot()).thenAnswer(inv -> sampleSnapshot(10.0));
        for (int i = 0; i < 20; i++) {
            service.sampleNow();
        }
        assertThat(service.getHistory(60)).hasSize(20);

        AppSettingsDto shrunk = new AppSettingsDto(5, 10, 200, 15, "docker", "dark");
        service.onSettingsUpdated(new SettingsUpdatedEvent(shrunk));
        assertThat(service.getHistory(60)).hasSize(10);
    }
}
