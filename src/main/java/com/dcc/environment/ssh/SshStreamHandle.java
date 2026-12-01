package com.dcc.environment.ssh;

import java.io.InputStream;
import java.util.concurrent.TimeUnit;

public interface SshStreamHandle extends AutoCloseable {

    InputStream getStdout();

    InputStream getStderr();

    /**
     * Waits up to the specified timeout for the remote command to exit and returns its exit code,
     * or {@code null} if unavailable.
     */
    Integer waitForExit(long timeout, TimeUnit unit);

    @Override
    void close();
}
