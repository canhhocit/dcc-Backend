package com.dcc.environment.service;

import com.dcc.auth.security.AuthContext;
import com.dcc.environment.dto.RootServerStatusEventDto;
import com.dcc.environment.entity.RemoteEnvironmentEntity;
import com.dcc.environment.repository.RemoteEnvironmentRepository;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Periodically probes root SSH servers (jumpEnvId == null) for active SSE subscribers
 * and emits realtime status-change events on ONLINE <-> OFFLINE transitions.
 */
@Service
public class RootServerHealthMonitorService {

    private static final Logger log = LoggerFactory.getLogger(RootServerHealthMonitorService.class);
    private static final long SSE_TIMEOUT_MS = 30 * 60 * 1000L;
    private static final long POLL_INTERVAL_SEC = 6L;
    private static final int TCP_TIMEOUT_MS = 3000;
    private static final String GLOBAL_KEY = "__global__";

    @FunctionalInterface
    public interface TcpProber {
        void probe(String host, int port, int timeoutMs) throws IOException;
    }

    private final RemoteEnvironmentRepository environmentRepo;
    private final TcpProber tcpProber;
    private final Map<String, Set<SseEmitter>> subscribersByUser = new ConcurrentHashMap<>();
    private final Map<String, String> lastStatusByEnvId = new ConcurrentHashMap<>();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "dcc-root-server-monitor");
        t.setDaemon(true);
        return t;
    });
    private long tickCount = 0;

    @Autowired
    public RootServerHealthMonitorService(RemoteEnvironmentRepository environmentRepo) {
        this(environmentRepo, (host, port, timeoutMs) -> {
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(host, port), timeoutMs);
            }
        });
    }

    RootServerHealthMonitorService(RemoteEnvironmentRepository environmentRepo, TcpProber tcpProber) {
        this.environmentRepo = environmentRepo;
        this.tcpProber = tcpProber;
    }

    @PostConstruct
    void start() {
        scheduler.scheduleWithFixedDelay(this::safePollOnce, 2, POLL_INTERVAL_SEC, TimeUnit.SECONDS);
    }

    @PreDestroy
    void stop() {
        scheduler.shutdownNow();
    }

    public SseEmitter subscribe() {
        String userKey = normalizeUserKey(AuthContext.currentUserId());
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        Set<SseEmitter> userEmitters = subscribersByUser.computeIfAbsent(userKey, k -> new CopyOnWriteArraySet<>());
        userEmitters.add(emitter);

        Runnable cleanup = () -> removeEmitter(userKey, emitter);
        emitter.onCompletion(cleanup);
        emitter.onTimeout(() -> {
            cleanup.run();
            completeQuietly(emitter);
        });
        emitter.onError(ex -> cleanup.run());

        try {
            emitter.send(SseEmitter.event()
                    .name("connected")
                    .data(Map.of("timestamp", Instant.now().toString())));
        } catch (IOException ex) {
            cleanup.run();
            completeQuietly(emitter);
            return emitter;
        }

        // Prime baseline immediately for this user if not yet cached
        scheduler.execute(() -> pollUser(userKey, false));
        return emitter;
    }

    void pollOnce() {
        tickCount++;
        boolean sendHeartbeat = (tickCount % 4 == 0);
        for (String userKey : new ArrayList<>(subscribersByUser.keySet())) {
            Set<SseEmitter> emitters = subscribersByUser.get(userKey);
            if (emitters == null || emitters.isEmpty()) {
                subscribersByUser.remove(userKey);
                continue;
            }
            pollUser(userKey, sendHeartbeat);
        }
    }

    private void safePollOnce() {
        try {
            pollOnce();
        } catch (Exception ex) {
            log.debug("Root server monitor cycle error: {}", ex.getMessage());
        }
    }

    private void pollUser(String userKey, boolean sendHeartbeat) {
        List<RemoteEnvironmentEntity> envs = GLOBAL_KEY.equals(userKey)
                ? environmentRepo.findAllByOrderByNameAsc()
                : environmentRepo.findAllByUserIdOrderByNameAsc(userKey);

        List<RemoteEnvironmentEntity> rootServers = envs.stream()
                .filter(e -> e.getJumpEnvId() == null || e.getJumpEnvId().isBlank())
                .toList();

        List<RootServerStatusEventDto> changes = new ArrayList<>();
        for (RemoteEnvironmentEntity env : rootServers) {
            String prev = lastStatusByEnvId.get(env.getId());
            String error = null;
            String current;
            try {
                tcpProber.probe(env.getHost(), env.getPort(), TCP_TIMEOUT_MS);
                current = "ONLINE";
            } catch (IOException ex) {
                current = "OFFLINE";
                error = ex.getMessage() != null ? ex.getMessage() : "Connection failed";
            }
            lastStatusByEnvId.put(env.getId(), current);

            if (prev != null && !prev.equals(current)) {
                changes.add(new RootServerStatusEventDto(
                        env.getId(),
                        env.getName(),
                        env.getHost(),
                        env.getPort(),
                        current,
                        prev,
                        Instant.now().toString(),
                        error
                ));
            }
        }

        Set<SseEmitter> emitters = subscribersByUser.get(userKey);
        if (emitters == null || emitters.isEmpty()) {
            return;
        }

        for (RootServerStatusEventDto event : changes) {
            sendEvent(userKey, emitters, "status-change", event);
        }
        if (sendHeartbeat && changes.isEmpty()) {
            sendEvent(userKey, emitters, "heartbeat", Map.of("timestamp", Instant.now().toString()));
        }
    }

    private void sendEvent(String userKey, Set<SseEmitter> emitters, String name, Object payload) {
        for (SseEmitter emitter : emitters) {
            try {
                emitter.send(SseEmitter.event()
                        .name(name)
                        .data(payload, MediaType.APPLICATION_JSON));
            } catch (IOException | IllegalStateException ex) {
                removeEmitter(userKey, emitter);
                completeQuietly(emitter);
            }
        }
    }

    private void removeEmitter(String userKey, SseEmitter emitter) {
        Set<SseEmitter> set = subscribersByUser.get(userKey);
        if (set != null) {
            set.remove(emitter);
            if (set.isEmpty()) {
                subscribersByUser.remove(userKey, set);
            }
        }
    }

    private static String normalizeUserKey(String userId) {
        return (userId == null || userId.isBlank()) ? GLOBAL_KEY : userId;
    }

    private static void completeQuietly(SseEmitter emitter) {
        try {
            emitter.complete();
        } catch (Exception ignored) {
            // Ignore already-completed emitter
        }
    }
}
