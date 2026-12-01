package com.dcc.environment.ssh;

import java.time.Duration;

public interface SshClientService {

    int DEFAULT_MAX_OUTPUT_BYTES = 2 * 1024 * 1024; // 2 MB

    SshCommandResult exec(SshConnectionSpec spec, String command, Duration timeout, int maxOutputBytes);

    default SshCommandResult exec(SshConnectionSpec spec, String command, Duration timeout) {
        return exec(spec, command, timeout, DEFAULT_MAX_OUTPUT_BYTES);
    }

    SshStreamHandle execStream(SshConnectionSpec spec, String command);
}
