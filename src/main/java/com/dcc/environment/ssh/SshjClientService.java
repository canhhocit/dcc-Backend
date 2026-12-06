package com.dcc.environment.ssh;

import com.dcc.common.exception.SshOperationException;
import com.dcc.common.exception.ValidationException;
import jakarta.annotation.PreDestroy;
import net.schmizz.sshj.DefaultConfig;
import net.schmizz.sshj.SSHClient;
import net.schmizz.sshj.common.Buffer;
import net.schmizz.sshj.connection.ConnectionException;
import net.schmizz.sshj.connection.channel.direct.LocalPortForwarder;
import net.schmizz.sshj.connection.channel.direct.Parameters;
import net.schmizz.sshj.connection.channel.direct.Session;
import net.schmizz.sshj.transport.TransportException;
import net.schmizz.sshj.transport.verification.HostKeyVerifier;
import net.schmizz.sshj.userauth.UserAuthException;
import net.schmizz.sshj.userauth.keyprovider.KeyProvider;
import net.schmizz.sshj.userauth.password.PasswordFinder;
import net.schmizz.sshj.userauth.password.PasswordUtils;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.security.Security;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * Reuses authenticated transports for command sessions while keeping streaming SSH connections independent.
 */
@Component
public class SshjClientService implements SshClientService {

    private static final Logger log = LoggerFactory.getLogger(SshjClientService.class);
    private static final long DEFAULT_CONNECTION_IDLE_TIMEOUT_MILLIS = 60_000L;
    private static final int DEFAULT_MAX_CACHED_CONNECTIONS = 32;
    private static final int CACHED_CONNECTION_SOCKET_TIMEOUT_MILLIS = 125_000;
    private static final long UNREACHABLE_COOLDOWN_NANOS = TimeUnit.SECONDS.toNanos(8);

    private record UnreachableEntry(long expiresAtNanos, String reason) {}

    static {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
    }

    private final int connectTimeoutMillis;
    private final long connectionIdleTimeoutNanos;
    private final int maxCachedConnections;
    private final Supplier<SSHClient> sshClientFactory;
    private final ConcurrentHashMap<SshConnectionSpec, CachedSshConnection> connectionCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, UnreachableEntry> unreachableCache = new ConcurrentHashMap<>();

    @Autowired
    public SshjClientService(
            @Value("${dcc.ssh.connect-timeout-seconds:4}") int connectTimeoutSeconds
    ) {
        this(connectTimeoutSeconds, () -> new SSHClient(new DefaultConfig()),
                Duration.ofMillis(DEFAULT_CONNECTION_IDLE_TIMEOUT_MILLIS), DEFAULT_MAX_CACHED_CONNECTIONS);
    }

    SshjClientService(
            int connectTimeoutSeconds,
            Supplier<SSHClient> sshClientFactory,
            Duration connectionIdleTimeout,
            int maxCachedConnections
    ) {
        this.connectTimeoutMillis = Math.max(1, connectTimeoutSeconds) * 1000;
        this.sshClientFactory = Objects.requireNonNull(sshClientFactory);
        this.connectionIdleTimeoutNanos = Math.max(1L, connectionIdleTimeout.toNanos());
        this.maxCachedConnections = Math.max(1, maxCachedConnections);
    }

    @Override
    public SshCommandResult exec(SshConnectionSpec spec, String command, Duration timeout, int maxOutputBytes) {
        long timeoutMs = Math.max(1000L, timeout != null ? timeout.toMillis() : 15_000L);
        int outputCap = Math.max(4096, maxOutputBytes);

        try {
            return executeCommand(spec, command, timeoutMs, outputCap);
        } catch (ValidationException ex) {
            throw ex;
        } catch (UserAuthException ex) {
            throw new SshOperationException("SSH_AUTH_FAILED", "SSH authentication failed: " + safeMessage(ex));
        } catch (IOException ex) {
            throw new SshOperationException("SSH_CONNECTION_FAILED", "SSH connection failed: " + safeMessage(ex));
        }
    }

    private SshCommandResult executeCommand(SshConnectionSpec spec, String command, long timeoutMs, int outputCap)
            throws IOException {
        SshCommandSession commandSession = openCommandSession(spec);
        try (commandSession; Session.Command cmd = commandSession.session.exec(command)) {
            AtomicBoolean truncated = new AtomicBoolean(false);
            AtomicInteger totalBytes = new AtomicInteger(0);

            ByteArrayOutputStream stdoutBuf = new ByteArrayOutputStream();
            ByteArrayOutputStream stderrBuf = new ByteArrayOutputStream();

            Thread stdoutThread = startBoundedDrain(cmd.getInputStream(), stdoutBuf, outputCap, totalBytes, truncated);
            Thread stderrThread = startBoundedDrain(cmd.getErrorStream(), stderrBuf, outputCap, totalBytes, truncated);

            boolean timedOut = false;
            try {
                cmd.join(timeoutMs, TimeUnit.MILLISECONDS);
                if (cmd.isOpen()) {
                    timedOut = true;
                    closeQuietly(cmd);
                }
            } catch (ConnectionException ex) {
                if (isTimeoutCause(ex)) {
                    timedOut = true;
                    closeQuietly(cmd);
                } else {
                    throw ex;
                }
            }

            joinQuietly(stdoutThread, 2000L);
            joinQuietly(stderrThread, 2000L);

            Integer exitStatus = cmd.getExitStatus();
            int exitCode = timedOut ? -1 : (exitStatus != null ? exitStatus : 0);

            return new SshCommandResult(
                    exitCode,
                    stdoutBuf.toString(StandardCharsets.UTF_8),
                    stderrBuf.toString(StandardCharsets.UTF_8),
                    timedOut,
                    truncated.get(),
                    commandSession.lease.connection().targetHostFingerprint
            );
        } catch (IOException ex) {
            invalidateConnection(spec, commandSession.lease.cachedConnection);
            throw ex;
        }
    }

    private SshCommandSession openCommandSession(SshConnectionSpec spec) throws IOException {
        SshConnectionLease lease = acquireConnection(spec);
        try {
            return new SshCommandSession(lease, lease.connection().targetClient.startSession());
        } catch (IOException firstFailure) {
            invalidateConnection(spec, lease.cachedConnection);
            lease.close();

            SshConnectionLease retryLease = acquireConnection(spec);
            try {
                return new SshCommandSession(retryLease, retryLease.connection().targetClient.startSession());
            } catch (IOException retryFailure) {
                invalidateConnection(spec, retryLease.cachedConnection);
                retryLease.close();
                throw retryFailure;
            }
        }
    }

    @Scheduled(fixedDelay = 15_000L)
    void evictIdleConnections() {
        long idleBefore = System.nanoTime() - connectionIdleTimeoutNanos;
        connectionCache.forEach((spec, connection) -> {
            if (connection.evictIfIdle(idleBefore)) {
                connectionCache.remove(spec, connection);
            }
        });
        evictOverflowConnections();
    }

    @PreDestroy
    void closeCachedConnections() {
        connectionCache.forEach((spec, connection) -> {
            if (connectionCache.remove(spec, connection)) {
                connection.evict();
            }
        });
    }

    private SshConnectionLease acquireConnection(SshConnectionSpec spec) throws IOException {
        String targetKey = spec.host() + ":" + spec.port();
        UnreachableEntry blocked = unreachableCache.get(targetKey);
        if (blocked != null) {
            if (System.nanoTime() < blocked.expiresAtNanos()) {
                throw new IOException("Máy chủ " + targetKey + " đang tắt hoặc không phản hồi SSH (" + blocked.reason() + ")");
            }
            unreachableCache.remove(targetKey, blocked);
        }

        while (true) {
            CachedSshConnection cached;
            try {
                cached = connectionCache.computeIfAbsent(spec, key -> {
                    AtomicReference<String> capturedFingerprint = new AtomicReference<>();
                    AtomicReference<String> mismatchedFingerprint = new AtomicReference<>();
                    try {
                        ManagedSshConnection connection = openConnection(
                                key,
                                CACHED_CONNECTION_SOCKET_TIMEOUT_MILLIS,
                                capturedFingerprint,
                                mismatchedFingerprint);
                        unreachableCache.remove(targetKey);
                        return new CachedSshConnection(connection);
                    } catch (IOException ex) {
                        if (!(ex instanceof UserAuthException)) {
                            unreachableCache.put(targetKey, new UnreachableEntry(
                                    System.nanoTime() + UNREACHABLE_COOLDOWN_NANOS,
                                    safeMessage(ex)));
                        }
                        throw new ConnectionCreationException(ex);
                    }
                });
            } catch (ConnectionCreationException ex) {
                throw ex.ioException;
            }

            SshConnectionLease lease = cached.acquire();
            if (lease != null) {
                evictOverflowConnections();
                return lease;
            }
            connectionCache.remove(spec, cached);
            cached.evict();
        }
    }

    private void invalidateConnection(SshConnectionSpec spec, CachedSshConnection connection) {
        connectionCache.remove(spec, connection);
        connection.evict();
    }

    private void evictOverflowConnections() {
        int excess = connectionCache.size() - maxCachedConnections;
        if (excess <= 0) {
            return;
        }

        List<Map.Entry<SshConnectionSpec, CachedSshConnection>> idleConnections = new ArrayList<>(connectionCache.entrySet());
        idleConnections.sort(Comparator.comparingLong(entry -> entry.getValue().lastUsedNanos()));
        for (Map.Entry<SshConnectionSpec, CachedSshConnection> entry : idleConnections) {
            if (connectionCache.size() <= maxCachedConnections) {
                return;
            }
            if (entry.getValue().evictIfIdle(Long.MAX_VALUE)
                    && connectionCache.remove(entry.getKey(), entry.getValue())) {
                log.debug("Closed least-recently-used SSH connection after cache limit was reached");
            }
        }
    }

    @Override
    public SshStreamHandle execStream(SshConnectionSpec spec, String command) {
        AtomicReference<String> capturedFingerprint = new AtomicReference<>();
        AtomicReference<String> mismatchedFingerprint = new AtomicReference<>();

        ManagedSshConnection conn = null;
        Session session = null;
        Session.Command cmd = null;
        try {
            // 0 socket timeout for long-lived streaming sessions
            conn = openConnection(spec, 0, capturedFingerprint, mismatchedFingerprint);
            session = conn.targetClient.startSession();
            cmd = session.exec(command);
            return new SshjStreamHandle(conn, session, cmd);
        } catch (ValidationException ex) {
            closeQuietly(cmd);
            closeQuietly(session);
            closeQuietly(conn);
            throw ex;
        } catch (UserAuthException ex) {
            closeQuietly(cmd);
            closeQuietly(session);
            closeQuietly(conn);
            throw new SshOperationException("SSH_AUTH_FAILED", "SSH authentication failed: " + safeMessage(ex));
        } catch (IOException ex) {
            closeQuietly(cmd);
            closeQuietly(session);
            closeQuietly(conn);
            if (mismatchedFingerprint.get() != null) {
                throw hostKeyMismatchException(spec.expectedHostFingerprint(), mismatchedFingerprint.get());
            }
            throw new SshOperationException("SSH_CONNECTION_FAILED", "SSH stream connection failed: " + safeMessage(ex));
        }
    }

    private ManagedSshConnection openConnection(
            SshConnectionSpec spec,
            int socketTimeoutMillis,
            AtomicReference<String> capturedFingerprint,
            AtomicReference<String> mismatchedFingerprint
    ) throws IOException {
        if (spec.jumpHost() == null) {
            SSHClient direct = createAndAuthenticateClient(
                    spec, spec.host(), spec.port(), socketTimeoutMillis, capturedFingerprint, mismatchedFingerprint);
            return new ManagedSshConnection(direct, null, null, null, capturedFingerprint.get());
        }

        AtomicReference<String> jumpCaptured = new AtomicReference<>();
        AtomicReference<String> jumpMismatched = new AtomicReference<>();
        SSHClient jumpClient = null;
        ServerSocket tunnelSocket = null;
        Thread forwarderThread = null;
        try {
            jumpClient = createAndAuthenticateClient(
                    spec.jumpHost(), spec.jumpHost().host(), spec.jumpHost().port(),
                    socketTimeoutMillis, jumpCaptured, jumpMismatched);

            tunnelSocket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            int localPort = tunnelSocket.getLocalPort();
            Parameters params = new Parameters("127.0.0.1", localPort, spec.host(), spec.port());
            LocalPortForwarder forwarder = jumpClient.newLocalPortForwarder(params, tunnelSocket);
            forwarderThread = new Thread(() -> {
                try {
                    forwarder.listen();
                } catch (IOException ignored) {
                    // Closed on tunnelSocket.close()
                }
            }, "ssh-jump-forwarder");
            forwarderThread.setDaemon(true);
            forwarderThread.start();

            SSHClient targetClient = createAndAuthenticateClient(
                    spec, "127.0.0.1", localPort, socketTimeoutMillis, capturedFingerprint, mismatchedFingerprint);
            return new ManagedSshConnection(
                    targetClient, tunnelSocket, jumpClient, forwarderThread, capturedFingerprint.get());
        } catch (ValidationException ex) {
            closeQuietly(tunnelSocket);
            closeQuietly(jumpClient);
            joinQuietly(forwarderThread, 100L);
            throw ex;
        } catch (IOException | RuntimeException ex) {
            closeQuietly(tunnelSocket);
            closeQuietly(jumpClient);
            joinQuietly(forwarderThread, 1000L);
            if (jumpMismatched.get() != null) {
                throw hostKeyMismatchException(spec.jumpHost().expectedHostFingerprint(), jumpMismatched.get());
            }
            throw ex;
        }
    }

    private SSHClient createAndAuthenticateClient(
            SshConnectionSpec spec,
            String connectHost,
            int connectPort,
            int socketTimeoutMillis,
            AtomicReference<String> capturedFingerprint,
            AtomicReference<String> mismatchedFingerprint
    ) throws IOException {
        SSHClient ssh = sshClientFactory.get();
        ssh.setConnectTimeout(connectTimeoutMillis);
        ssh.setTimeout(socketTimeoutMillis);

        String expectedFp = normalizeFingerprint(spec.expectedHostFingerprint());

        ssh.addHostKeyVerifier(new HostKeyVerifier() {
            @Override
            public boolean verify(String hostname, int port, PublicKey key) {
                String actualFp = computeSha256Fingerprint(key);
                capturedFingerprint.set(actualFp);
                if (expectedFp == null) {
                    return true;
                }
                if (expectedFp.equals(actualFp)) {
                    return true;
                }
                mismatchedFingerprint.set(actualFp);
                return false;
            }

            @Override
            public List<String> findExistingAlgorithms(String hostname, int port) {
                return Collections.emptyList();
            }
        });

        try {
            ssh.connect(connectHost, connectPort);
        } catch (TransportException ex) {
            closeQuietly(ssh);
            if (mismatchedFingerprint.get() != null) {
                throw hostKeyMismatchException(expectedFp, mismatchedFingerprint.get());
            }
            throw ex;
        } catch (IOException ex) {
            closeQuietly(ssh);
            throw ex;
        }

        try {
            authenticate(ssh, spec);
            return ssh;
        } catch (IOException | RuntimeException ex) {
            closeQuietly(ssh);
            throw ex;
        }
    }

    private void authenticate(SSHClient ssh, SshConnectionSpec spec) throws IOException {
        SshAuthType authType = spec.authType();
        if (authType == null || authType == SshAuthType.NONE) {
            throw new ValidationException("SSH authentication type is required");
        }

        switch (authType) {
            case PASSWORD -> {
                if (spec.secret() == null || spec.secret().isEmpty()) {
                    throw new ValidationException("SSH password is required for PASSWORD authentication");
                }
                ssh.authPassword(spec.username(), spec.secret());
            }
            case KEY_PATH -> {
                if (spec.keyPath() == null || spec.keyPath().isBlank()) {
                    throw new ValidationException("SSH key path is required for KEY_PATH authentication");
                }
                Path path = Paths.get(spec.keyPath().trim());
                if (!Files.exists(path) || !Files.isRegularFile(path)) {
                    throw new ValidationException("SSH private key file does not exist: " + path);
                }
                if (!Files.isReadable(path)) {
                    throw new ValidationException("SSH private key file is not readable: " + path);
                }
                PasswordFinder finder = buildPasswordFinder(spec.passphrase());
                KeyProvider keyProvider = finder != null
                        ? ssh.loadKeys(path.toString(), finder)
                        : ssh.loadKeys(path.toString());
                ssh.authPublickey(spec.username(), keyProvider);
            }
            case PRIVATE_KEY -> {
                if (spec.secret() == null || spec.secret().isBlank()) {
                    throw new ValidationException("SSH private key content is required for PRIVATE_KEY authentication");
                }
                PasswordFinder finder = buildPasswordFinder(spec.passphrase());
                KeyProvider keyProvider = ssh.loadKeys(spec.secret(), null, finder);
                ssh.authPublickey(spec.username(), keyProvider);
            }
            default -> throw new ValidationException("Unsupported SSH auth type: " + authType);
        }
    }

    private PasswordFinder buildPasswordFinder(String passphrase) {
        if (passphrase == null || passphrase.isEmpty()) {
            return null;
        }
        return PasswordUtils.createOneOff(passphrase.toCharArray());
    }

    public static String computeSha256Fingerprint(PublicKey key) {
        try {
            byte[] wireBytes = new Buffer.PlainBuffer().putPublicKey(key).getCompactData();
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(wireBytes);
            return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(hash);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }

    private static String normalizeFingerprint(String fp) {
        if (fp == null || fp.isBlank()) {
            return null;
        }
        return fp.trim();
    }

    private static ValidationException hostKeyMismatchException(String expected, String actual) {
        return new ValidationException(
                "HOST_KEY_MISMATCH",
                "SSH host key fingerprint mismatch. Expected '" + expected + "' but server presented '" + actual + "'",
                Map.of(
                        "expectedFingerprint", expected != null ? expected : "",
                        "actualFingerprint", actual != null ? actual : ""
                )
        );
    }

    private static Thread startBoundedDrain(
            InputStream inputStream,
            ByteArrayOutputStream target,
            int maxBytes,
            AtomicInteger sharedTotal,
            AtomicBoolean truncated
    ) {
        Thread thread = new Thread(() -> {
            byte[] buffer = new byte[8192];
            try {
                int read;
                while ((read = inputStream.read(buffer)) != -1) {
                    int remaining = maxBytes - sharedTotal.get();
                    if (remaining > 0) {
                        int toWrite = Math.min(read, remaining);
                        target.write(buffer, 0, toWrite);
                        sharedTotal.addAndGet(toWrite);
                        if (toWrite < read) {
                            truncated.set(true);
                        }
                    } else {
                        truncated.set(true);
                    }
                }
            } catch (IOException ignored) {
                // Stream closed on timeout or disconnect
            }
        }, "ssh-output-drain");
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    private static void joinQuietly(Thread thread, long timeoutMs) {
        if (thread == null || thread == Thread.currentThread()) {
            return;
        }
        try {
            thread.join(timeoutMs);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private static boolean isTimeoutCause(Throwable ex) {
        Throwable cur = ex;
        while (cur != null) {
            if (cur instanceof java.util.concurrent.TimeoutException || cur instanceof java.net.SocketTimeoutException) {
                return true;
            }
            cur = cur.getCause();
        }
        return false;
    }

    private static String safeMessage(Throwable ex) {
        String msg = ex.getMessage();
        return (msg == null || msg.isBlank()) ? ex.getClass().getSimpleName() : msg.trim();
    }

    private static void closeQuietly(AutoCloseable closeable) {
        if (closeable == null) {
            return;
        }
        try {
            closeable.close();
        } catch (Exception ignored) {
        }
    }

    private final class CachedSshConnection {
        private final ManagedSshConnection connection;
        private int activeLeases;
        private long lastUsedNanos = System.nanoTime();
        private boolean evicted;

        private CachedSshConnection(ManagedSshConnection connection) {
            this.connection = connection;
        }

        private synchronized SshConnectionLease acquire() {
            if (evicted || !connection.isConnected()) {
                evicted = true;
                closeIfIdle();
                return null;
            }
            activeLeases++;
            lastUsedNanos = System.nanoTime();
            return new SshConnectionLease(this);
        }

        private synchronized void release() {
            if (activeLeases > 0) {
                activeLeases--;
            }
            lastUsedNanos = System.nanoTime();
            closeIfIdle();
        }

        private synchronized boolean evictIfIdle(long idleBeforeNanos) {
            if (evicted) {
                return activeLeases == 0;
            }
            if (activeLeases != 0 || lastUsedNanos > idleBeforeNanos) {
                return false;
            }
            evicted = true;
            closeIfIdle();
            return true;
        }

        private synchronized void evict() {
            evicted = true;
            closeIfIdle();
        }

        private synchronized long lastUsedNanos() {
            return lastUsedNanos;
        }

        private void closeIfIdle() {
            if (evicted && activeLeases == 0) {
                connection.close();
            }
        }
    }

    private static final class SshConnectionLease implements AutoCloseable {
        private final CachedSshConnection cachedConnection;
        private final AtomicBoolean released = new AtomicBoolean(false);

        private SshConnectionLease(CachedSshConnection cachedConnection) {
            this.cachedConnection = cachedConnection;
        }

        private ManagedSshConnection connection() {
            return cachedConnection.connection;
        }

        @Override
        public void close() {
            if (released.compareAndSet(false, true)) {
                cachedConnection.release();
            }
        }
    }

    private static final class SshCommandSession implements AutoCloseable {
        private final SshConnectionLease lease;
        private final Session session;

        private SshCommandSession(SshConnectionLease lease, Session session) {
            this.lease = lease;
            this.session = session;
        }

        @Override
        public void close() {
            closeQuietly(session);
            lease.close();
        }
    }

    private static final class ConnectionCreationException extends RuntimeException {
        private final IOException ioException;

        private ConnectionCreationException(IOException ioException) {
            super(ioException);
            this.ioException = ioException;
        }
    }

    private static final class ManagedSshConnection implements AutoCloseable {
        final SSHClient targetClient;
        final ServerSocket tunnelSocket;
        final SSHClient jumpClient;
        final Thread forwarderThread;
        final String targetHostFingerprint;
        private final AtomicBoolean closed = new AtomicBoolean(false);

        ManagedSshConnection(
                SSHClient targetClient,
                ServerSocket tunnelSocket,
                SSHClient jumpClient,
                Thread forwarderThread,
                String targetHostFingerprint
        ) {
            this.targetClient = targetClient;
            this.tunnelSocket = tunnelSocket;
            this.jumpClient = jumpClient;
            this.forwarderThread = forwarderThread;
            this.targetHostFingerprint = targetHostFingerprint;
        }

        boolean isConnected() {
            return !closed.get()
                    && targetClient.isConnected()
                    && (jumpClient == null || jumpClient.isConnected());
        }

        @Override
        public void close() {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            closeQuietly(targetClient);
            closeQuietly(tunnelSocket);
            closeQuietly(jumpClient);
            joinQuietly(forwarderThread, 100L);
        }
    }

    private static final class SshjStreamHandle implements SshStreamHandle {

        private final ManagedSshConnection connection;
        private final Session session;
        private final Session.Command command;
        private final AtomicBoolean closed = new AtomicBoolean(false);

        private SshjStreamHandle(ManagedSshConnection connection, Session session, Session.Command command) {
            this.connection = connection;
            this.session = session;
            this.command = command;
        }

        @Override
        public InputStream getStdout() {
            return command.getInputStream();
        }

        @Override
        public InputStream getStderr() {
            return command.getErrorStream();
        }

        @Override
        public Integer waitForExit(long timeout, TimeUnit unit) {
            try {
                command.join(timeout, unit);
                return command.getExitStatus();
            } catch (Exception ex) {
                return command.getExitStatus();
            }
        }

        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) {
                closeQuietly(command);
                closeQuietly(session);
                closeQuietly(connection);
                log.debug("Closed SSH stream handle");
            }
        }
    }
}
