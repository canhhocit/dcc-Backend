package com.dcc.environment.docker;

import com.dcc.environment.ssh.SshStreamHandle;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.TimeUnit;

/**
 * Adapts a remote SSH streaming command to the {@link Process} API so the existing
 * log streaming pipeline can be reused unchanged. Destroying the process closes the SSH channel.
 */
public class SshStreamProcess extends Process {

    private final SshStreamHandle handle;
    private volatile Integer exitCode;
    private volatile boolean destroyed;

    public SshStreamProcess(SshStreamHandle handle) {
        this.handle = handle;
    }

    @Override
    public OutputStream getOutputStream() {
        return OutputStream.nullOutputStream();
    }

    @Override
    public InputStream getInputStream() {
        return handle.getStdout();
    }

    @Override
    public InputStream getErrorStream() {
        return handle.getStderr();
    }

    @Override
    public int waitFor() throws InterruptedException {
        while (!waitFor(1, TimeUnit.SECONDS)) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException();
            }
        }
        return exitValue();
    }

    @Override
    public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
        if (exitCode != null) {
            return true;
        }
        if (destroyed) {
            exitCode = -1;
            return true;
        }
        Integer code = handle.waitForExit(timeout, unit);
        if (code != null) {
            exitCode = code;
            return true;
        }
        return false;
    }

    @Override
    public int exitValue() {
        if (exitCode == null) {
            if (destroyed) {
                return -1;
            }
            throw new IllegalThreadStateException("Remote process has not exited");
        }
        return exitCode;
    }

    @Override
    public boolean isAlive() {
        return !destroyed && exitCode == null;
    }

    @Override
    public void destroy() {
        destroyed = true;
        handle.close();
    }

    @Override
    public Process destroyForcibly() {
        destroy();
        return this;
    }
}
