package com.dcc.environment.metrics;

import com.dcc.analytics.service.PortalAnalyticsService;
import com.dcc.common.exception.SshOperationException;
import com.dcc.environment.event.EnvironmentChangedEvent;
import com.dcc.environment.service.EnvironmentService;
import com.dcc.environment.service.ResolvedRemoteEnvironment;
import com.dcc.environment.ssh.SshClientService;
import com.dcc.environment.ssh.SshCommandResult;
import com.dcc.settings.dto.AppSettingsDto;
import com.dcc.settings.event.SettingsUpdatedEvent;
import com.dcc.settings.service.SettingsService;
import com.dcc.system.dto.HostInfoDto;
import com.dcc.system.dto.SystemMetricsSnapshot;
import com.dcc.system.dto.SystemOverviewDto;
import com.dcc.system.service.MetricsRingBuffer;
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
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Collects remote Ubuntu/Linux system metrics over SSH with per-environment in-memory ring buffers
 * and on-demand SSE polling that runs ONLY while at least one SSE client is connected.
 */
@Service
public class SshLinuxSystemMetricsProvider {

    private static final Logger log = LoggerFactory.getLogger(SshLinuxSystemMetricsProvider.class);
    private static final Duration HOST_INFO_CACHE_TTL = Duration.ofSeconds(30);

    private final EnvironmentService environmentService;
    private final SshClientService sshClientService;
    private final SshLinuxMetricsParser parser;
    private final SettingsService settingsService;
    private final int defaultHistorySize;
    private final int maxHistorySize;
    private final long sseTimeoutMillis;
    private final Duration commandTimeout;

    private final ConcurrentHashMap<String, MetricsRingBuffer> ringBuffers = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CachedHostInfo> hostInfoCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, RemoteStreamSession> activeStreams = new ConcurrentHashMap<>();
    private final Object streamLock = new Object();

    private final ScheduledExecutorService scheduler;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private PortalAnalyticsService portalAnalyticsService;

    public SshLinuxSystemMetricsProvider(
            EnvironmentService environmentService,
            SshClientService sshClientService,
            SshLinuxMetricsParser parser,
            SettingsService settingsService,
            @Value("${dcc.metrics.default-history-size:60}") int defaultHistorySize,
            @Value("${dcc.metrics.max-history-size:300}") int maxHistorySize,
            @Value("${dcc.metrics.sse-timeout-millis:0}") long sseTimeoutMillis,
            @Value("${dcc.ssh.command-timeout-seconds:15}") int commandTimeoutSeconds
    ) {
        this.environmentService = environmentService;
        this.sshClientService = sshClientService;
        this.parser = parser;
        this.settingsService = settingsService;
        this.defaultHistorySize = defaultHistorySize;
        this.maxHistorySize = Math.min(maxHistorySize, MetricsRingBuffer.MAX_CAPACITY);
        this.sseTimeoutMillis = sseTimeoutMillis;
        this.commandTimeout = Duration.ofSeconds(Math.max(5, commandTimeoutSeconds));

        AtomicInteger threadCounter = new AtomicInteger(1);
        this.scheduler = Executors.newScheduledThreadPool(4, r -> {
            Thread t = new Thread(r, "dcc-remote-metrics-" + threadCounter.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
    }

    public SystemOverviewDto getOverview(String envId) {
        ResolvedRemoteEnvironment env = environmentService.resolveRemoteEnvironment(envId);
        HostInfoDto hostInfo = getOrFetchHostInfo(env);
        SystemMetricsSnapshot snapshot = sampleNow(env);
        return new SystemOverviewDto(hostInfo, snapshot);
    }

    public List<SystemMetricsSnapshot> getHistory(String envId, int limit) {
        ResolvedRemoteEnvironment env = environmentService.resolveRemoteEnvironment(envId);
        int clamped = Math.max(1, Math.min(limit, maxHistorySize));
        MetricsRingBuffer buffer = getOrCreateBuffer(env.id());
        if (buffer.size() == 0) {
            sampleNow(env);
        }
        return buffer.getLatest(clamped);
    }

    public SseEmitter subscribeMetrics(String envId) {
        // Validate environment exists before opening SSE stream
        ResolvedRemoteEnvironment env = environmentService.resolveRemoteEnvironment(envId);
        String resolvedId = env.id();

        SseEmitter emitter = new SseEmitter(sseTimeoutMillis);
        Runnable cleanup = () -> removeEmitter(resolvedId, emitter);
        emitter.onCompletion(cleanup);
        emitter.onTimeout(() -> {
            cleanup.run();
            completeQuietly(emitter);
        });
        emitter.onError(ex -> cleanup.run());

        synchronized (streamLock) {
            RemoteStreamSession session = activeStreams.computeIfAbsent(resolvedId, id -> new RemoteStreamSession());
            session.emitters.add(emitter);
            if (session.pollingTask == null || session.pollingTask.isCancelled()) {
                int intervalSeconds = resolveRemoteIntervalSeconds();
                session.pollingTask = scheduler.scheduleAtFixedRate(
                        () -> pollAndBroadcast(resolvedId),
                        0,
                        intervalSeconds,
                        TimeUnit.SECONDS
                );
                log.info("Started on-demand remote metrics polling for env={} every {}s", resolvedId, intervalSeconds);
            }
        }

        // Send latest cached snapshot immediately if one already exists
        MetricsRingBuffer buffer = ringBuffers.get(resolvedId);
        if (buffer != null) {
            buffer.getLatestOne().ifPresent(latest -> {
                try {
                    emitter.send(SseEmitter.event()
                            .name("metrics")
                            .data(latest, MediaType.APPLICATION_JSON));
                } catch (IOException | IllegalStateException ex) {
                    cleanup.run();
                    completeQuietly(emitter);
                }
            });
        }

        return emitter;
    }

    public int getActiveSubscriberCount(String envId) {
        RemoteStreamSession session = activeStreams.get(envId);
        return session == null ? 0 : session.emitters.size();
    }

    public boolean isPollingActive(String envId) {
        RemoteStreamSession session = activeStreams.get(envId);
        return session != null && session.pollingTask != null && !session.pollingTask.isCancelled();
    }

    @EventListener
    public void onEnvironmentChanged(EnvironmentChangedEvent event) {
        if (event == null || event.environmentId() == null) {
            return;
        }
        String envId = event.environmentId();
        hostInfoCache.remove(envId);
        if (event.changeType() == EnvironmentChangedEvent.ChangeType.DELETED) {
            evictEnvironment(envId);
        }
    }

    @EventListener
    public void onSettingsUpdated(SettingsUpdatedEvent event) {
        if (event == null || event.settings() == null) {
            return;
        }
        AppSettingsDto updated = event.settings();
        for (MetricsRingBuffer buffer : ringBuffers.values()) {
            buffer.resize(updated.metricsHistorySize());
        }
    }

    public void evictEnvironment(String envId) {
        ringBuffers.remove(envId);
        hostInfoCache.remove(envId);
        synchronized (streamLock) {
            RemoteStreamSession session = activeStreams.remove(envId);
            if (session != null) {
                if (session.pollingTask != null) {
                    session.pollingTask.cancel(true);
                }
                for (SseEmitter emitter : session.emitters) {
                    completeQuietly(emitter);
                }
                session.emitters.clear();
                log.info("Evicted remote metrics state and stopped polling for env={}", envId);
            }
        }
    }

    @PreDestroy
    public void shutdown() {
        synchronized (streamLock) {
            for (RemoteStreamSession session : activeStreams.values()) {
                if (session.pollingTask != null) {
                    session.pollingTask.cancel(true);
                }
                for (SseEmitter emitter : session.emitters) {
                    completeQuietly(emitter);
                }
                session.emitters.clear();
            }
            activeStreams.clear();
        }
        scheduler.shutdownNow();
        ringBuffers.clear();
        hostInfoCache.clear();
    }

    private HostInfoDto getOrFetchHostInfo(ResolvedRemoteEnvironment env) {
        CachedHostInfo cached = hostInfoCache.get(env.id());
        if (cached != null && Duration.between(cached.fetchedAt(), Instant.now()).compareTo(HOST_INFO_CACHE_TTL) < 0) {
            return cached.hostInfo();
        }
        SshCommandResult result = sshClientService.exec(env.connectionSpec(), SshLinuxMetricsParser.HOST_INFO_COMMAND, commandTimeout);
        if (result.timedOut()) {
            throw new SshOperationException("SSH_TIMEOUT", "Timed out collecting host info from remote server '" + env.name() + "'");
        }
        HostInfoDto info = parser.parseHostInfo(result.stdout());
        hostInfoCache.put(env.id(), new CachedHostInfo(info, Instant.now()));
        return info;
    }

    private SystemMetricsSnapshot sampleNow(ResolvedRemoteEnvironment env) {
        SshCommandResult result = sshClientService.exec(env.connectionSpec(), SshLinuxMetricsParser.METRICS_COMMAND, commandTimeout);
        if (result.timedOut()) {
            throw new SshOperationException("SSH_TIMEOUT", "Timed out collecting metrics from remote server '" + env.name() + "'");
        }
        SystemMetricsSnapshot snapshot = parser.parseMetricsSnapshot(result.stdout());
        if (portalAnalyticsService != null) {
            snapshot = snapshot.withInteractionsLastMinute(portalAnalyticsService.countRecentInteractions(60));
        }
        getOrCreateBuffer(env.id()).push(snapshot);
        return snapshot;
    }

    private void pollAndBroadcast(String envId) {
        RemoteStreamSession session = activeStreams.get(envId);
        if (session == null || session.emitters.isEmpty()) {
            stopPollingIfEmpty(envId);
            return;
        }
        try {
            ResolvedRemoteEnvironment env = environmentService.resolveRemoteEnvironment(envId);
            SystemMetricsSnapshot snapshot = sampleNow(env);
            for (SseEmitter emitter : session.emitters) {
                try {
                    emitter.send(SseEmitter.event()
                            .name("metrics")
                            .data(snapshot, MediaType.APPLICATION_JSON));
                } catch (IOException | IllegalStateException ex) {
                    removeEmitter(envId, emitter);
                    completeQuietly(emitter);
                }
            }
        } catch (Exception ex) {
            log.warn("Remote metrics polling error for env={}: {}", envId, ex.getMessage());
        }
    }

    private void removeEmitter(String envId, SseEmitter emitter) {
        synchronized (streamLock) {
            RemoteStreamSession session = activeStreams.get(envId);
            if (session == null) {
                return;
            }
            session.emitters.remove(emitter);
            if (session.emitters.isEmpty()) {
                if (session.pollingTask != null) {
                    session.pollingTask.cancel(false);
                    session.pollingTask = null;
                }
                activeStreams.remove(envId);
                log.info("Stopped on-demand remote metrics polling for env={} (no active SSE clients)", envId);
            }
        }
    }

    private void stopPollingIfEmpty(String envId) {
        synchronized (streamLock) {
            RemoteStreamSession session = activeStreams.get(envId);
            if (session != null && session.emitters.isEmpty()) {
                if (session.pollingTask != null) {
                    session.pollingTask.cancel(false);
                    session.pollingTask = null;
                }
                activeStreams.remove(envId);
            }
        }
    }

    private MetricsRingBuffer getOrCreateBuffer(String envId) {
        return ringBuffers.computeIfAbsent(envId, id -> {
            AppSettingsDto settings = settingsService.getSettings();
            int size = settings != null ? settings.metricsHistorySize() : defaultHistorySize;
            return new MetricsRingBuffer(size);
        });
    }

    private int resolveRemoteIntervalSeconds() {
        AppSettingsDto settings = settingsService.getSettings();
        int configured = settings != null ? settings.metricsIntervalSeconds() : 2;
        return Math.max(2, Math.min(configured, 30));
    }

    private void completeQuietly(SseEmitter emitter) {
        try {
            emitter.complete();
        } catch (Exception ignored) {
        }
    }

    private record CachedHostInfo(HostInfoDto hostInfo, Instant fetchedAt) {
    }

    private static final class RemoteStreamSession {
        final Set<SseEmitter> emitters = new CopyOnWriteArraySet<>();
        ScheduledFuture<?> pollingTask;
    }
}
