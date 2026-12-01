package com.dcc.environment.service;

import com.dcc.environment.entity.RemoteEnvironmentEntity;
import com.dcc.environment.ssh.SshConnectionSpec;

public record ResolvedRemoteEnvironment(
        RemoteEnvironmentEntity entity,
        SshConnectionSpec connectionSpec
) {
    public String id() {
        return entity.getId();
    }

    public String name() {
        return entity.getName();
    }

    public boolean dockerEnabled() {
        return entity.isDockerEnabled();
    }
}
