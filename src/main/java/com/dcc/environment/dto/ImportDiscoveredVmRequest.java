package com.dcc.environment.dto;

import java.util.List;

public record ImportDiscoveredVmRequest(
        String name,
        String host,
        Integer port,
        String username,
        String authType,
        String keyPath,
        String secret,
        String passphrase,
        Boolean inheritCredentials,
        Boolean dockerEnabled,
        List<String> pinnedServices
) {
}
