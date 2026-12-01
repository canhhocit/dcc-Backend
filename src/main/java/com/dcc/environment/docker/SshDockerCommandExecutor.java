package com.dcc.environment.docker;

import com.dcc.common.exception.DockerUnavailableException;
import com.dcc.common.exception.SshOperationException;
import com.dcc.docker.cli.DockerCommandExecutor;
import com.dcc.docker.cli.DockerCommandResult;
import com.dcc.docker.validation.DockerInputValidator;
import com.dcc.environment.ssh.SshClientService;
import com.dcc.environment.ssh.SshCommandResult;
import com.dcc.environment.ssh.SshConnectionSpec;
import com.dcc.environment.ssh.SshShellQuoter;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Executes allow-listed Docker CLI subcommands on a remote Linux host over SSH.
 * The subcommand is validated against the same allow-list as local execution, and every
 * argument is single-quoted for POSIX sh, so no user input can alter the remote command line.
 */
public class SshDockerCommandExecutor implements DockerCommandExecutor {

    static final String REMOTE_DOCKER_BINARY = "docker";

    private final SshClientService sshClientService;
    private final SshConnectionSpec spec;
    private final DockerInputValidator validator;
    private final String environmentName;

    public SshDockerCommandExecutor(
            SshClientService sshClientService,
            SshConnectionSpec spec,
            DockerInputValidator validator,
            String environmentName
    ) {
        this.sshClientService = sshClientService;
        this.spec = spec;
        this.validator = validator;
        this.environmentName = environmentName;
    }

    @Override
    public DockerCommandResult execute(String subcommand, List<String> args, Duration timeout, int maxOutputBytes) {
        String command = buildCommand(subcommand, args);
        try {
            SshCommandResult result = sshClientService.exec(spec, command, timeout, maxOutputBytes);
            return new DockerCommandResult(
                    result.exitCode(),
                    result.stdout() != null ? result.stdout() : "",
                    result.stderr() != null ? result.stderr() : "",
                    result.timedOut(),
                    result.truncated()
            );
        } catch (SshOperationException ex) {
            throw new DockerUnavailableException(
                    "Cannot reach remote server '" + environmentName + "' over SSH: " + ex.getMessage()
            );
        }
    }

    @Override
    public Process startStreamingProcess(String subcommand, List<String> args) {
        String command = buildCommand(subcommand, args);
        try {
            return new SshStreamProcess(sshClientService.execStream(spec, command));
        } catch (SshOperationException ex) {
            throw new DockerUnavailableException(
                    "Cannot reach remote server '" + environmentName + "' over SSH: " + ex.getMessage()
            );
        }
    }

    String buildCommand(String subcommand, List<String> args) {
        String safeSubcommand = validator.validateSubcommand(subcommand);
        List<String> parts = new ArrayList<>();
        parts.add(safeSubcommand);
        if (args != null) {
            parts.addAll(args);
        }
        return SshShellQuoter.buildCommand(REMOTE_DOCKER_BINARY, parts);
    }
}
