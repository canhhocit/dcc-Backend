package com.dcc.environment.ssh;

import com.dcc.common.exception.SshOperationException;
import net.schmizz.sshj.SSHClient;
import net.schmizz.sshj.connection.ConnectionException;
import net.schmizz.sshj.connection.channel.direct.Session;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SshjClientServiceTest {

    @Test
    void reusesAuthenticatedConnectionButOpensANewSessionForEachCommand() throws Exception {
        SSHClient client = mockConnectedClient();
        Session firstSession = mockSession("first");
        Session secondSession = mockSession("second");
        when(client.startSession()).thenReturn(firstSession, secondSession);

        AtomicInteger connectionsCreated = new AtomicInteger();
        SshjClientService service = new SshjClientService(
                1,
                () -> {
                    connectionsCreated.incrementAndGet();
                    return client;
                },
                Duration.ofMinutes(1),
                4
        );

        try {
            SshConnectionSpec spec = connectionSpec("host-a", "credential-a");

            SshCommandResult first = service.exec(spec, "first-command", Duration.ofSeconds(5));
            SshCommandResult second = service.exec(spec, "second-command", Duration.ofSeconds(5));

            assertTrue(first.isSuccess());
            assertEquals("first", first.stdout());
            assertTrue(second.isSuccess());
            assertEquals("second", second.stdout());
            assertEquals(1, connectionsCreated.get());
            verify(client, times(1)).connect("host-a", 22);
            verify(client, times(2)).startSession();
        } finally {
            service.closeCachedConnections();
        }
    }

    @Test
    void expiresIdleConnectionAndCreatesANewOneOnNextCommand() throws Exception {
        SSHClient firstClient = mockConnectedClient();
        SSHClient secondClient = mockConnectedClient();
        Session firstSession = mockSession("first");
        Session secondSession = mockSession("second");
        when(firstClient.startSession()).thenReturn(firstSession);
        when(secondClient.startSession()).thenReturn(secondSession);

        List<SSHClient> clients = new ArrayList<>(List.of(firstClient, secondClient));
        AtomicInteger nextClient = new AtomicInteger();
        SshjClientService service = new SshjClientService(
                1,
                () -> clients.get(nextClient.getAndIncrement()),
                Duration.ofMillis(1),
                4
        );

        try {
            SshConnectionSpec spec = connectionSpec("host-a", "credential-a");
            service.exec(spec, "first-command", Duration.ofSeconds(5));

            Thread.sleep(10L);
            service.evictIdleConnections();

            service.exec(spec, "second-command", Duration.ofSeconds(5));

            verify(firstClient).close();
            verify(secondClient).connect("host-a", 22);
            assertEquals(2, nextClient.get());
        } finally {
            service.closeCachedConnections();
        }
    }

    @Test
    void usesDifferentConnectionsWhenCredentialsChange() throws Exception {
        SSHClient firstClient = mockConnectedClient();
        SSHClient secondClient = mockConnectedClient();
        Session firstSession = mockSession("first");
        Session secondSession = mockSession("second");
        when(firstClient.startSession()).thenReturn(firstSession);
        when(secondClient.startSession()).thenReturn(secondSession);

        AtomicInteger nextClient = new AtomicInteger();
        List<SSHClient> clients = List.of(firstClient, secondClient);
        SshjClientService service = new SshjClientService(
                1,
                () -> clients.get(nextClient.getAndIncrement()),
                Duration.ofMinutes(1),
                4
        );

        try {
            service.exec(connectionSpec("host-a", "credential-a"), "first-command", Duration.ofSeconds(5));
            service.exec(connectionSpec("host-a", "credential-b"), "second-command", Duration.ofSeconds(5));

            assertEquals(2, nextClient.get());
            verify(firstClient).connect("host-a", 22);
            verify(secondClient).connect("host-a", 22);
        } finally {
            service.closeCachedConnections();
        }
    }

    @Test
    void invalidatesFailedTransportWithoutRetryingTheCommand() throws Exception {
        SSHClient firstClient = mockConnectedClient();
        SSHClient secondClient = mockConnectedClient();
        Session failingSession = mock(Session.class);
        Session workingSession = mockSession("done");
        when(firstClient.startSession()).thenReturn(failingSession);
        when(secondClient.startSession()).thenReturn(workingSession);
        doThrow(new ConnectionException("connection closed"))
                .when(failingSession).exec("side-effecting-command");

        AtomicInteger nextClient = new AtomicInteger();
        List<SSHClient> clients = List.of(firstClient, secondClient);
        SshjClientService service = new SshjClientService(
                1,
                () -> clients.get(nextClient.getAndIncrement()),
                Duration.ofMinutes(1),
                4
        );

        try {
            SshConnectionSpec spec = connectionSpec("host-a", "credential-a");

            assertThrows(
                    SshOperationException.class,
                    () -> service.exec(spec, "side-effecting-command", Duration.ofSeconds(5))
            );
            SshCommandResult result = service.exec(spec, "side-effecting-command", Duration.ofSeconds(5));

            assertTrue(result.isSuccess());
            assertEquals(2, nextClient.get());
            verify(failingSession).exec("side-effecting-command");
            verify(secondClient).startSession();
        } finally {
            service.closeCachedConnections();
        }
    }

    private static SSHClient mockConnectedClient() {
        SSHClient client = mock(SSHClient.class);
        when(client.isConnected()).thenReturn(true);
        return client;
    }

    private static Session mockSession(String output) throws Exception {
        Session session = mock(Session.class);
        Session.Command command = mock(Session.Command.class);
        when(session.exec(anyString())).thenReturn(command);
        when(command.getInputStream()).thenReturn(
                new ByteArrayInputStream(output.getBytes(StandardCharsets.UTF_8)));
        when(command.getErrorStream()).thenReturn(new ByteArrayInputStream(new byte[0]));
        when(command.isOpen()).thenReturn(false);
        return session;
    }

    private static SshConnectionSpec connectionSpec(String host, String secret) {
        return new SshConnectionSpec(host, 22, "user", SshAuthType.PASSWORD,
                null, secret, null, null);
    }
}
