package com.dcc.docker.dto;

import java.util.List;

public record ImagePullResultDto(
        String reference,
        String status,
        List<String> outputLines
) {
}
