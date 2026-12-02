package com.dcc.environment.service;

import com.dcc.auth.security.AuthContext;
import com.dcc.auth.security.UserPrincipal;
import com.dcc.environment.entity.RemoteEnvironmentEntity;
import com.dcc.environment.repository.RemoteEnvironmentRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RootServerHealthMonitorServiceTest {

    @AfterEach
    void cleanup() {
        AuthContext.clear();
    }

    @Test
    void probesOnlyRootServersAndDetectsTransitions() {
        RemoteEnvironmentRepository repo = mock(RemoteEnvironmentRepository.class);
        RemoteEnvironmentEntity root = new RemoteEnvironmentEntity();
        root.setId("env-dc");
        root.setUserId("u1");
        root.setName("DC-wifi");
        root.setHost("118.70.117.152");
        root.setPort(5505);
        root.setJumpEnvId(null);

        RemoteEnvironmentEntity childVm = new RemoteEnvironmentEntity();
        childVm.setId("env-vm");
        childVm.setUserId("u1");
        childVm.setName("dc-app-01");
        childVm.setHost("192.168.131.20");
        childVm.setPort(22);
        childVm.setJumpEnvId("env-dc");

        when(repo.findAllByUserIdOrderByNameAsc("u1")).thenReturn(List.of(root, childVm));

        AtomicBoolean reachable = new AtomicBoolean(true);
        AtomicInteger probeCount = new AtomicInteger(0);
        RootServerHealthMonitorService service = new RootServerHealthMonitorService(repo, (host, port, timeoutMs) -> {
            probeCount.incrementAndGet();
            assertEquals("118.70.117.152", host);
            assertEquals(5505, port);
            if (!reachable.get()) {
                throw new IOException("Connection timed out");
            }
        });

        AuthContext.set(new UserPrincipal("u1", "tester", "USER"));
        assertNotNull(service.subscribe());

        // Baseline poll -> ONLINE
        service.pollOnce();
        int afterFirst = probeCount.get();

        // Transition ONLINE -> OFFLINE
        reachable.set(false);
        service.pollOnce();
        assertEquals(afterFirst + 1, probeCount.get());

        // Transition OFFLINE -> ONLINE
        reachable.set(true);
        service.pollOnce();
        assertEquals(afterFirst + 2, probeCount.get());
        service.stop();
    }
}
