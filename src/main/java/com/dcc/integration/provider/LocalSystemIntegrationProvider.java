package com.dcc.integration.provider;

import com.dcc.integration.dto.IntegrationStatusDto;
import org.springframework.stereotype.Component;

@Component
public class LocalSystemIntegrationProvider implements IntegrationProvider {

    @Override
    public String id() {
        return "local-system";
    }

    @Override
    public String name() {
        return "Local System";
    }

    @Override
    public String category() {
        return "Host Monitoring";
    }

    @Override
    public String phase() {
        return "Phase 1";
    }

    @Override
    public IntegrationStatusDto getStatus() {
        return new IntegrationStatusDto(
                id(),
                name(),
                category(),
                "CONNECTED",
                true,
                phase(),
                "Real-time local CPU, memory, disk, and network telemetry via OSHI."
        );
    }
}
