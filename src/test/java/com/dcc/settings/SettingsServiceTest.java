package com.dcc.settings;

import com.dcc.audit.service.AuditService;
import com.dcc.common.exception.ValidationException;
import com.dcc.settings.dto.AppSettingsDto;
import com.dcc.settings.entity.AppSettingsEntity;
import com.dcc.settings.event.SettingsUpdatedEvent;
import com.dcc.settings.repository.AppSettingsRepository;
import com.dcc.settings.service.SettingsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SettingsServiceTest {

    @Mock
    private AppSettingsRepository repository;

    @Mock
    private AuditService auditService;

    @Mock
    private ApplicationEventPublisher eventPublisher;

    private SettingsService settingsService;

    @BeforeEach
    void setUp() {
        settingsService = new SettingsService(repository, auditService, eventPublisher);
    }

    @Test
    void returnsDefaultsWhenNoRowExists() {
        when(repository.findById(AppSettingsEntity.SINGLETON_ID)).thenReturn(Optional.empty());

        AppSettingsDto dto = settingsService.getSettings();
        assertThat(dto).isEqualTo(AppSettingsDto.defaults());
    }

    @Test
    void updatesSettingsRecordsAuditAndPublishesEvent() {
        AppSettingsEntity existing = new AppSettingsEntity();
        when(repository.findById(AppSettingsEntity.SINGLETON_ID)).thenReturn(Optional.of(existing));
        when(repository.save(any(AppSettingsEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        AppSettingsDto request = new AppSettingsDto(5, 120, 500, 30, "C:\\Program Files\\Docker\\Docker\\resources\\bin\\docker.exe", "light");
        AppSettingsDto updated = settingsService.updateSettings(request);

        assertThat(updated.metricsIntervalSeconds()).isEqualTo(5);
        assertThat(updated.metricsHistorySize()).isEqualTo(120);
        assertThat(updated.defaultLogTail()).isEqualTo(500);
        assertThat(updated.dockerCommandTimeoutSeconds()).isEqualTo(30);
        assertThat(updated.theme()).isEqualTo("light");

        verify(auditService).record(eq("SETTINGS_UPDATE"), eq("SETTINGS"), eq("app"), eq("SUCCESS"), any());
        ArgumentCaptor<SettingsUpdatedEvent> captor = ArgumentCaptor.forClass(SettingsUpdatedEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue().settings()).isEqualTo(updated);
    }

    @Test
    void rejectsShellMetacharactersInDockerCliPath() {
        AppSettingsDto bad1 = new AppSettingsDto(2, 60, 200, 15, "docker;calc.exe", "dark");
        AppSettingsDto bad2 = new AppSettingsDto(2, 60, 200, 15, "-badflag", "dark");
        AppSettingsDto bad3 = new AppSettingsDto(2, 60, 200, 15, "docker | whoami", "dark");

        assertThatThrownBy(() -> settingsService.updateSettings(bad1)).isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> settingsService.updateSettings(bad2)).isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> settingsService.updateSettings(bad3)).isInstanceOf(ValidationException.class);
    }
}
