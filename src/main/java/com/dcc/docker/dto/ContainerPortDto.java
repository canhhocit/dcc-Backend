package com.dcc.docker.dto;

public record ContainerPortDto(
        String containerPort,
        String hostIp,
        String hostPort,
        String protocol
) {
}
