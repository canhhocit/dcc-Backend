package com.dcc.environment.dto;

public record DiscoveredVmDto(
        String name,
        String provider,
        String state,
        String ipAddress,
        boolean alreadyAdded,
        String existingEnvId
) {
}
