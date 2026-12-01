package com.dcc.docker.dto;

import java.util.List;
import java.util.Map;

public record ContainerDetailDto(
        String id,
        String shortId,
        String name,
        String image,
        String state,
        String status,
        String createdAt,
        String startedAt,
        int restartCount,
        String platform,
        String command,
        List<String> envKeys,
        List<ContainerMountDto> mounts,
        List<ContainerPortDto> ports,
        List<String> networks,
        Map<String, String> labels
) {
}
