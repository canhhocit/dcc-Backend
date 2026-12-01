package com.dcc.environment.ssh;

import com.dcc.common.exception.SshOperationException;
import com.dcc.common.exception.ValidationException;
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
import org.springframework.beans.factory.annotation.Value;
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
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

@Component
public class SshjClientService implements SshClientService {

    private static final Logger log = LoggerFactory.getLogger(SshjClientService.class);

    static {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
    }

    private final int connectTimeoutMillis;

    public SshjClientService(
            @Value("${dcc.ssh.connect-timeout-seconds:10}") int connectTimeoutSeconds
    ) {
        this.connectTimeoutMillis = Math.max(1, connectTimeoutSeconds) * 1000;
    }

    @Override
    public SshCommandResult exec(SshConnectionSpec spec, String command, Duration timeout, int maxOutputBytes) {
        long timeoutMs = Math.max(1000L, timeout != null ? timeout.toMillis() : 15_000L);
        int outputCap = Math.max(4096, maxOutputBytes);

        AtomicReference<String> capturedFingerprint = new AtomicReference<>();
        AtomicReference<String> mismatchedFingerprint = new AtomicReference<>();

        try (ManagedSshConnection conn = openConnection(spec, (int) Math.min(timeoutMs + 5000L, Integer.MAX_VALUE),
                capturedFingerprint, mismatchedFingerprint)) {
            try (Session session = conn.targetClient.startSession();
                 Session.Command cmd = session.exec(command)) {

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
                        capturedFingerprint.get()
                );
            }
        } catch (ValidationException ex) {
            throw ex;
        } catch (UserAuthException ex) {
            throw new SshOperationException("SSH_AUTH_FAILED", "SSH authentication failed: " + safeMessage(ex));
        } catch (IOException ex) {
            if (mismatchedFingerprint.get() != null) {
                throw hostKeyMismatchException(spec.expectedHostFingerprint(), mismatchedFingerprint.get());
            }
            throw new SshOperationException("SSH_CONNECTION_FAILED", "SSH connection failed: " + safeMessage(ex));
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
            return new ManagedSshConnection(direct, null, null);
        }

        AtomicReference<String> jumpCaptured = new AtomicReference<>();
        AtomicReference<String> jumpMismatched = new AtomicReference<>();
        SSHClient jumpClient = null;
        ServerSocket tunnelSocket = null;
        try {
            jumpClient = createAndAuthenticateClient(
                    spec.jumpHost(), spec.jumpHost().host(), spec.jumpHost().port(),
                    socketTimeoutMillis, jumpCaptured, jumpMismatched);

            tunnelSocket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            int localPort = tunnelSocket.getLocalPort();
            Parameters params = new Parameters("127.0.0.1", localPort, spec.host(), spec.port());
            LocalPortForwarder forwarder = jumpClient.newLocalPortForwarder(params, tunnelSocket);
            Thread forwarderThread = new Thread(() -> {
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
            return new ManagedSshConnection(targetClient, tunnelSocket, jumpClient);
        } catch (ValidationException ex) {
            closeQuietly(tunnelSocket);
            closeQuietly(jumpClient);
            throw ex;
        } catch (IOException | RuntimeException ex) {
            closeQuietly(tunnelSocket);
            closeQuietly(jumpClient);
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
        SSHClient ssh = new SSHClient(new DefaultConfig());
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

    private static final class ManagedSshConnection implements AutoCloseable {
        final SSHClient targetClient;
        final ServerSocket tunnelSocket;
        final SSHClient jumpClient;

        ManagedSshConnection(SSHClient targetClient, ServerSocket tunnelSocket, SSHClient jumpClient) {
            this.targetClient = targetClient;
            this.tunnelSocket = tunnelSocket;
            this.jumpClient = jumpClient;
        }

        @Override
        public void close() {
            closeQuietly(targetClient);
            closeQuietly(tunnelSocket);
            closeQuietly(jumpClient);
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
