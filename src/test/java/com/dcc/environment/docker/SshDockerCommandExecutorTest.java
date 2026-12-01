package com.dcc.environment.docker;

import com.dcc.common.exception.ValidationException;
import com.dcc.docker.cli.DockerCommandResult;
import com.dcc.docker.validation.DockerInputValidator;
import com.dcc.environment.ssh.SshAuthType;
import com.dcc.environment.ssh.SshClientService;
import com.dcc.environment.ssh.SshCommandResult;
import com.dcc.environment.ssh.SshConnectionSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SshDockerCommandExecutorTest {

    @Mock
    private SshClientService sshClientService;

    private final DockerInputValidator validator = new DockerInputValidator();

    private final SshConnectionSpec spec = new SshConnectionSpec(
            "203.0.113.10", 22, "ubuntu", SshAuthType.PASSWORD, null, "pass", null, "SHA256:abc"
    );

    @Test
    void buildsAllowListedAndQuotedDockerCommand() {
        SshDockerCommandExecutor executor = new SshDockerCommandExecutor(sshClientService, spec, validator, "ubuntu-vps");

        String cmd = executor.buildCommand("ps", List.of("-a", "--format", "{{json .}}"));
        assertEquals("docker 'ps' '-a' '--format' '{{json .}}'", cmd);

        when(sshClientService.exec(eq(spec), eq(cmd), eq(Duration.ofSeconds(10)), anyInt()))
                .thenReturn(new SshCommandResult(0, "{\"ID\":\"abc\"}", "", false, false, "SHA256:abc"));

        DockerCommandResult res = executor.execute("ps", List.of("-a", "--format", "{{json .}}"), Duration.ofSeconds(10));
        assertTrue(res.isSuccess());
        assertEquals("{\"ID\":\"abc\"}", res.stdout());
    }

    @Test
    void rejectsNonAllowListedSubcommands() {
        SshDockerCommandExecutor executor = new SshDockerCommandExecutor(sshClientService, spec, validator, "ubuntu-vps");
        assertThrows(ValidationException.class, () -> executor.buildCommand("exec", List.of("web", "sh")));
        assertThrows(ValidationException.class, () -> executor.buildCommand("rm", List.of("-f", "web")));
    }
}
