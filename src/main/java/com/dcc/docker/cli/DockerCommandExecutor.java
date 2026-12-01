package com.dcc.docker.cli;

import java.io.IOException;
import java.time.Duration;
import java.util.List;

public interface DockerCommandExecutor {

    int DEFAULT_MAX_OUTPUT_BYTES = 2 * 1024 * 1024; // 2 MB

    DockerCommandResult execute(String subcommand, List<String> args, Duration timeout, int maxOutputBytes);

    default DockerCommandResult execute(String subcommand, List<String> args, Duration timeout) {
        return execute(subcommand, args, timeout, DEFAULT_MAX_OUTPUT_BYTES);
    }

    Process startStreamingProcess(String subcommand, List<String> args) throws IOException;
}
