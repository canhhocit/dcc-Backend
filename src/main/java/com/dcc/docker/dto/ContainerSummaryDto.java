package com.dcc.docker.dto;

import java.util.List;

public record ContainerSummaryDto(
        String id,
        String shortId,
        String name,
        String image,
        String state,
        String status,
        String createdAt,
        List<String> ports
) {
}
