package com.dcc.integration.service;

import com.dcc.integration.dto.IntegrationStatusDto;
import com.dcc.integration.provider.IntegrationProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class IntegrationRegistryService {

    private static final Logger log = LoggerFactory.getLogger(IntegrationRegistryService.class);

    private static final List<IntegrationStatusDto> PLANNED_INTEGRATIONS = List.of(
            new IntegrationStatusDto(
                    "jenkins",
                    "Jenkins",
                    "CI/CD",
                    "PLANNED",
                    false,
                    "Phase 4",
                    "Inspect Jenkins jobs, pipeline builds, console logs, and trigger builds."
            ),
            new IntegrationStatusDto(
                    "argocd",
                    "ArgoCD",
                    "GitOps",
                    "PLANNED",
                    false,
                    "Phase 5",
                    "Monitor ArgoCD application sync health, revision drift, and deployment status."
            )
    );

    private final List<IntegrationProvider> providers;

    public IntegrationRegistryService(List<IntegrationProvider> providers) {
        this.providers = providers == null ? List.of() : List.copyOf(providers);
    }

    public List<IntegrationStatusDto> listIntegrations() {
        Map<String, IntegrationStatusDto> byId = new LinkedHashMap<>();

        for (IntegrationProvider provider : providers) {
            try {
                IntegrationStatusDto status = provider.getStatus();
                if (status != null) {
                    byId.put(provider.id(), status);
                }
            } catch (Exception ex) {
                log.warn("Integration provider '{}' failed to report status: {}", provider.id(), ex.getMessage());
                byId.put(provider.id(), new IntegrationStatusDto(
                        provider.id(),
                        provider.name(),
                        provider.category(),
                        "UNAVAILABLE",
                        false,
                        provider.phase(),
                        "Provider status check failed: " + ex.getMessage()
                ));
            }
        }

        for (IntegrationStatusDto planned : PLANNED_INTEGRATIONS) {
            byId.putIfAbsent(planned.id(), planned);
        }

        List<IntegrationStatusDto> result = new ArrayList<>(byId.values());
        result.sort(Comparator.comparingInt(this::phaseOrder).thenComparing(IntegrationStatusDto::name));
        return result;
    }

    private int phaseOrder(IntegrationStatusDto dto) {
        if (dto.phase() == null) {
            return 99;
        }
        String digits = dto.phase().replaceAll("[^0-9]", "");
        if (digits.isEmpty()) {
            return 99;
        }
        try {
            return Integer.parseInt(digits);
        } catch (NumberFormatException ex) {
            return 99;
        }
    }
}
