package com.dcc.settings.service;

import com.dcc.audit.service.AuditService;
import com.dcc.auth.security.AuthContext;
import com.dcc.common.exception.ValidationException;
import com.dcc.settings.dto.AppSettingsDto;
import com.dcc.settings.entity.AppSettingsEntity;
import com.dcc.settings.entity.UserSettingsEntity;
import com.dcc.settings.event.SettingsUpdatedEvent;
import com.dcc.settings.repository.AppSettingsRepository;
import com.dcc.settings.repository.UserSettingsRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

@Service
public class SettingsService {

    private static final Pattern DISALLOWED_CLI_CHARS = Pattern.compile("[;|&`$<>\\r\\n\\t\"']");

    private final AppSettingsRepository repository;
    private final UserSettingsRepository userSettingsRepository;
    private final AuditService auditService;
    private final ApplicationEventPublisher eventPublisher;
    private final AtomicReference<AppSettingsDto> cachedSettings = new AtomicReference<>();

    @Autowired
    public SettingsService(
            AppSettingsRepository repository,
            UserSettingsRepository userSettingsRepository,
            AuditService auditService,
            ApplicationEventPublisher eventPublisher
    ) {
        this.repository = repository;
        this.userSettingsRepository = userSettingsRepository;
        this.auditService = auditService;
        this.eventPublisher = eventPublisher;
    }

    public SettingsService(
            AppSettingsRepository repository,
            AuditService auditService,
            ApplicationEventPublisher eventPublisher
    ) {
        this(repository, null, auditService, eventPublisher);
    }

    @Transactional(readOnly = true)
    public AppSettingsDto getSettings() {
        String userId = AuthContext.currentUserId();
        if (userId != null && userSettingsRepository != null) {
            return userSettingsRepository.findById(userId)
                    .map(this::toUserDto)
                    .orElseGet(AppSettingsDto::defaults);
        }
        AppSettingsDto cached = cachedSettings.get();
        if (cached != null) {
            return cached;
        }
        AppSettingsDto loaded = repository.findById(AppSettingsEntity.SINGLETON_ID)
                .map(this::toDto)
                .orElseGet(AppSettingsDto::defaults);
        cachedSettings.compareAndSet(null, loaded);
        return loaded;
    }

    @Transactional
    public AppSettingsDto updateSettings(AppSettingsDto request) {
        validateRequest(request);

        String trimmedCliPath = request.dockerCliPath().trim();
        String userId = AuthContext.currentUserId();
        if (userId != null && userSettingsRepository != null) {
            UserSettingsEntity userEntity = userSettingsRepository.findById(userId)
                    .orElseGet(UserSettingsEntity::new);
            userEntity.setUserId(userId);
            userEntity.setMetricsIntervalSeconds(request.metricsIntervalSeconds());
            userEntity.setMetricsHistorySize(request.metricsHistorySize());
            userEntity.setDefaultLogTail(request.defaultLogTail());
            userEntity.setDockerCommandTimeoutSeconds(request.dockerCommandTimeoutSeconds());
            userEntity.setDockerCliPath(trimmedCliPath);
            userEntity.setTheme(request.theme());
            userEntity.setUpdatedAt(Instant.now().toString());
            UserSettingsEntity savedUser = userSettingsRepository.save(userEntity);
            return toUserDto(savedUser);
        }

        AppSettingsEntity entity = repository.findById(AppSettingsEntity.SINGLETON_ID)
                .orElseGet(AppSettingsEntity::new);
        entity.setId(AppSettingsEntity.SINGLETON_ID);
        entity.setMetricsIntervalSeconds(request.metricsIntervalSeconds());
        entity.setMetricsHistorySize(request.metricsHistorySize());
        entity.setDefaultLogTail(request.defaultLogTail());
        entity.setDockerCommandTimeoutSeconds(request.dockerCommandTimeoutSeconds());
        entity.setDockerCliPath(trimmedCliPath);
        entity.setTheme(request.theme());
        entity.setUpdatedAt(Instant.now().toString());

        AppSettingsEntity saved = repository.save(entity);
        AppSettingsDto updated = toDto(saved);
        cachedSettings.set(updated);

        auditService.record(
                "SETTINGS_UPDATE",
                "SETTINGS",
                "app",
                "SUCCESS",
                String.format(
                        "Updated settings (interval=%ds, history=%d, logTail=%d, dockerTimeout=%ds, theme=%s)",
                        updated.metricsIntervalSeconds(),
                        updated.metricsHistorySize(),
                        updated.defaultLogTail(),
                        updated.dockerCommandTimeoutSeconds(),
                        updated.theme()
                )
        );

        eventPublisher.publishEvent(new SettingsUpdatedEvent(updated));
        return updated;
    }

    public void evictCache() {
        cachedSettings.set(null);
    }

    private void validateRequest(AppSettingsDto dto) {
        if (dto == null) {
            throw new ValidationException("Settings payload is required");
        }
        String cliPath = dto.dockerCliPath() == null ? "" : dto.dockerCliPath().trim();
        if (cliPath.isEmpty()) {
            throw new ValidationException("dockerCliPath must not be blank", Map.of("dockerCliPath", "Must not be blank"));
        }
        if (DISALLOWED_CLI_CHARS.matcher(cliPath).find()) {
            throw new ValidationException(
                    "dockerCliPath contains disallowed characters",
                    Map.of("dockerCliPath", "Contains shell metacharacters or control characters")
            );
        }
        if (cliPath.startsWith("-")) {
            throw new ValidationException(
                    "dockerCliPath must not start with '-'",
                    Map.of("dockerCliPath", "Must not start with '-'")
            );
        }
    }

    private AppSettingsDto toDto(AppSettingsEntity entity) {
        return new AppSettingsDto(
                entity.getMetricsIntervalSeconds(),
                entity.getMetricsHistorySize(),
                entity.getDefaultLogTail(),
                entity.getDockerCommandTimeoutSeconds(),
                entity.getDockerCliPath(),
                entity.getTheme()
        );
    }

    private AppSettingsDto toUserDto(UserSettingsEntity entity) {
        return new AppSettingsDto(
                entity.getMetricsIntervalSeconds(),
                entity.getMetricsHistorySize(),
                entity.getDefaultLogTail(),
                entity.getDockerCommandTimeoutSeconds(),
                entity.getDockerCliPath(),
                entity.getTheme()
        );
    }
}
