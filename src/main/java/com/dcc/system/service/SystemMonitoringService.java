package com.dcc.system.service;

import com.dcc.analytics.service.PortalAnalyticsService;
import com.dcc.settings.dto.AppSettingsDto;
import com.dcc.settings.event.SettingsUpdatedEvent;
import com.dcc.settings.service.SettingsService;
import com.dcc.system.dto.SystemHealthDto;
import com.dcc.system.dto.SystemMetricsSnapshot;
import com.dcc.system.dto.SystemOverviewDto;
import com.dcc.system.provider.SystemMetricsProvider;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

@Service
public class SystemMonitoringService {

    private static final Logger log = LoggerFactory.getLogger(SystemMonitoringService.class);

    private final SystemMetricsProvider metricsProvider;
    private final SettingsService settingsService;
    private final MetricsRingBuffer ringBuffer;
    private final Set<SseEmitter> emitters = new CopyOnWriteArraySet<>();
    private final Instant startedAt = Instant.now();

    private final String appVersion;
    private final boolean samplerEnabled;
    private final int maxHistorySize;
    private final long sseTimeoutMillis;

    private final ScheduledExecutorService scheduler;
    private final Object scheduleLock = new Object();
    private ScheduledFuture<?> samplerTask;
    private int currentIntervalSeconds;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private PortalAnalyticsService portalAnalyticsService;

    public SystemMonitoringService(
            SystemMetricsProvider metricsProvider,
            SettingsService settingsService,
            @Value("${dcc.version:0.1.0}") String appVersion,
            @Value("${dcc.metrics.enabled:true}") boolean samplerEnabled,
            @Value("${dcc.metrics.default-history-size:60}") int defaultHistorySize,
            @Value("${dcc.metrics.max-history-size:300}") int maxHistorySize,
            @Value("${dcc.metrics.sse-timeout-millis:0}") long sseTimeoutMillis
    ) {
        this.metricsProvider = metricsProvider;
        this.settingsService = settingsService;
        this.appVersion = appVersion;
        this.samplerEnabled = samplerEnabled;
        this.maxHistorySize = Math.min(maxHistorySize, MetricsRingBuffer.MAX_CAPACITY);
        this.sseTimeoutMillis = sseTimeoutMillis;
        this.ringBuffer = new MetricsRingBuffer(defaultHistorySize);
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "dcc-metrics-sampler");
            t.setDaemon(true);
            return t;
        });
    }

    @PostConstruct
    public void init() {
        AppSettingsDto settings = settingsService.getSettings();
        ringBuffer.resize(settings.metricsHistorySize());
        if (samplerEnabled) {
            sampleAndBroadcast();
            scheduleSampler(settings.metricsIntervalSeconds());
        }
    }

    @PreDestroy
    public void shutdown() {
        synchronized (scheduleLock) {
            if (samplerTask != null) {
                samplerTask.cancel(false);
            }
        }
        scheduler.shutdownNow();
        for (SseEmitter emitter : emitters) {
            try {
                emitter.complete();
            } catch (Exception ignored) {
            }
        }
        emitters.clear();
    }

    @EventListener
    public void onSettingsUpdated(SettingsUpdatedEvent event) {
        if (event == null || event.settings() == null) {
            return;
        }
        AppSettingsDto updated = event.settings();
        ringBuffer.resize(updated.metricsHistorySize());
        if (samplerEnabled && updated.metricsIntervalSeconds() != currentIntervalSeconds) {
            scheduleSampler(updated.metricsIntervalSeconds());
        }
    }

    public SystemHealthDto getHealth() {
        long uptimeSeconds = Math.max(0L, Duration.between(startedAt, Instant.now()).getSeconds());
        return new SystemHealthDto("UP", appVersion, uptimeSeconds, Instant.now());
    }

    public SystemOverviewDto getOverview() {
        SystemMetricsSnapshot snapshot = ringBuffer.getLatestOne()
                .orElseGet(this::sampleNow);
        return new SystemOverviewDto(metricsProvider.getHostInfo(), snapshot);
    }

    public List<SystemMetricsSnapshot> getHistory(int limit) {
        int clamped = Math.max(1, Math.min(limit, maxHistorySize));
        if (ringBuffer.size() == 0) {
            sampleNow();
        }
        return ringBuffer.getLatest(clamped);
    }

    public SseEmitter subscribeMetrics() {
        SseEmitter emitter = new SseEmitter(sseTimeoutMillis);
        Runnable cleanup = () -> emitters.remove(emitter);
        emitter.onCompletion(cleanup);
        emitter.onTimeout(() -> {
            cleanup.run();
            emitter.complete();
        });
        emitter.onError(ex -> cleanup.run());

        emitters.add(emitter);

        ringBuffer.getLatestOne().ifPresent(latest -> {
            try {
                emitter.send(SseEmitter.event()
                        .name("metrics")
                        .data(latest, MediaType.APPLICATION_JSON));
            } catch (IOException | IllegalStateException ex) {
                emitters.remove(emitter);
                emitter.complete();
            }
        });

        return emitter;
    }

    public SystemMetricsSnapshot sampleNow() {
        SystemMetricsSnapshot snapshot = metricsProvider.captureSnapshot();
        if (portalAnalyticsService != null) {
            snapshot = snapshot.withInteractionsLastMinute(portalAnalyticsService.countRecentInteractions(60));
        }
        ringBuffer.push(snapshot);
        return snapshot;
    }

    public void sampleAndBroadcast() {
        try {
            SystemMetricsSnapshot snapshot = sampleNow();
            broadcast(snapshot);
        } catch (Exception ex) {
            log.warn("System metrics sampling error: {}", ex.getMessage());
        }
    }

    public int getActiveSubscriberCount() {
        return emitters.size();
    }

    private void broadcast(SystemMetricsSnapshot snapshot) {
        if (emitters.isEmpty()) {
            return;
        }
        for (SseEmitter emitter : emitters) {
            try {
                emitter.send(SseEmitter.event()
                        .name("metrics")
                        .data(snapshot, MediaType.APPLICATION_JSON));
            } catch (IOException | IllegalStateException ex) {
                emitters.remove(emitter);
                try {
                    emitter.complete();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private void scheduleSampler(int intervalSeconds) {
        int safeInterval = Math.max(1, Math.min(intervalSeconds, 30));
        synchronized (scheduleLock) {
            if (samplerTask != null) {
                samplerTask.cancel(false);
            }
            this.currentIntervalSeconds = safeInterval;
            this.samplerTask = scheduler.scheduleAtFixedRate(
                    this::sampleAndBroadcast,
                    safeInterval,
                    safeInterval,
                    TimeUnit.SECONDS
            );
            log.info("System metrics sampler scheduled every {}s", safeInterval);
        }
    }
}
