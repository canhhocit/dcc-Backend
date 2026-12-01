package com.dcc.docker.cli;

public record DockerCommandResult(
        int exitCode,
        String stdout,
        String stderr,
        boolean timedOut,
        boolean truncated
) {
    public boolean isSuccess() {
        return exitCode == 0 && !timedOut;
    }
}
