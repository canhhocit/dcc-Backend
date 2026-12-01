package com.dcc.environment.ssh;

public record SshCommandResult(
        int exitCode,
        String stdout,
        String stderr,
        boolean timedOut,
        boolean truncated,
        String hostFingerprint
) {
    public boolean isSuccess() {
        return !timedOut && exitCode == 0;
    }
}
