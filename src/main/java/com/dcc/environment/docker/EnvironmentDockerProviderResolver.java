package com.dcc.environment.docker;

import com.dcc.common.exception.DockerUnavailableException;
import com.dcc.docker.parser.DockerOutputParser;
import com.dcc.docker.provider.DockerProvider;
import com.dcc.docker.provider.DockerProviderResolver;
import com.dcc.docker.provider.LocalDockerCliProvider;
import com.dcc.docker.validation.DockerInputValidator;
import com.dcc.environment.service.EnvironmentService;
import com.dcc.environment.service.ResolvedRemoteEnvironment;
import com.dcc.environment.ssh.SshClientService;
import com.dcc.settings.service.SettingsService;
import org.springframework.stereotype.Component;

/**
 * Routes Docker operations to the local Docker CLI or to a remote Linux host over SSH,
 * reusing the same provider/parsing logic for both.
 */
@Component
public class EnvironmentDockerProviderResolver implements DockerProviderResolver {

    private final DockerProvider localProvider;
    private final EnvironmentService environmentService;
    private final SshClientService sshClientService;
    private final DockerOutputParser outputParser;
    private final DockerInputValidator validator;
    private final SettingsService settingsService;

    public EnvironmentDockerProviderResolver(
            DockerProvider localProvider,
            EnvironmentService environmentService,
            SshClientService sshClientService,
            DockerOutputParser outputParser,
            DockerInputValidator validator,
            SettingsService settingsService
    ) {
        this.localProvider = localProvider;
        this.environmentService = environmentService;
        this.sshClientService = sshClientService;
        this.outputParser = outputParser;
        this.validator = validator;
        this.settingsService = settingsService;
    }

    @Override
    public DockerProvider resolve(String envId) {
        if (DockerProviderResolver.isLocal(envId)) {
            return localProvider;
        }
        ResolvedRemoteEnvironment env = environmentService.resolveRemoteEnvironment(envId);
        if (!env.dockerEnabled()) {
            throw new DockerUnavailableException(
                    "Docker management is disabled for remote server '" + env.name() + "'. Enable it in Servers settings."
            );
        }
        SshDockerCommandExecutor executor = new SshDockerCommandExecutor(
                sshClientService, env.connectionSpec(), validator, env.name());
        return new LocalDockerCliProvider(executor, outputParser, validator, settingsService);
    }
}
