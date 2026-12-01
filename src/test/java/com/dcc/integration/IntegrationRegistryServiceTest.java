package com.dcc.integration;

import com.dcc.integration.dto.IntegrationStatusDto;
import com.dcc.integration.provider.IntegrationProvider;
import com.dcc.integration.provider.LocalSystemIntegrationProvider;
import com.dcc.integration.service.IntegrationRegistryService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class IntegrationRegistryServiceTest {

    @Test
    void listsActiveProvidersAndPlannedRoadmapSlotsInPhaseOrder() {
        IntegrationProvider mockDocker = new IntegrationProvider() {
            @Override
            public String id() { return "docker"; }
            @Override
            public String name() { return "Docker Engine"; }
            @Override
            public String category() { return "Container Runtime"; }
            @Override
            public String phase() { return "Phase 2"; }
            @Override
            public IntegrationStatusDto getStatus() {
                return new IntegrationStatusDto(id(), name(), category(), "DISCONNECTED", false, phase(), "Docker Engine is stopped");
            }
        };

        IntegrationRegistryService registry = new IntegrationRegistryService(
                List.of(mockDocker, new LocalSystemIntegrationProvider())
        );

        List<IntegrationStatusDto> items = registry.listIntegrations();
        assertThat(items).extracting(IntegrationStatusDto::id)
                .containsExactly("local-system", "docker", "jenkins", "argocd");
        assertThat(items.get(0).available()).isTrue();
        assertThat(items.get(1).available()).isFalse();
        assertThat(items.get(2).status()).isEqualTo("PLANNED");
        assertThat(items.get(3).status()).isEqualTo("PLANNED");
    }

    @Test
    void isolatesProviderFailureWithoutBreakingRegistry() {
        IntegrationProvider broken = new IntegrationProvider() {
            @Override
            public String id() { return "broken-provider"; }
            @Override
            public String name() { return "Broken"; }
            @Override
            public String category() { return "Test"; }
            @Override
            public String phase() { return "Phase 3"; }
            @Override
            public IntegrationStatusDto getStatus() {
                throw new IllegalStateException("boom");
            }
        };

        IntegrationRegistryService registry = new IntegrationRegistryService(
                List.of(new LocalSystemIntegrationProvider(), broken)
        );

        List<IntegrationStatusDto> items = registry.listIntegrations();
        assertThat(items).anySatisfy(item -> {
            assertThat(item.id()).isEqualTo("broken-provider");
            assertThat(item.available()).isFalse();
            assertThat(item.status()).isEqualTo("UNAVAILABLE");
        });
    }
}
