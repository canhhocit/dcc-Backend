package com.dcc.argocd.integration;

import com.dcc.argocd.repository.ArgoCdConnectionRepository;
import com.dcc.integration.dto.IntegrationStatusDto;
import com.dcc.integration.provider.IntegrationProvider;
import org.springframework.stereotype.Component;

@Component
public class ArgoCdIntegrationProvider implements IntegrationProvider {

    private final ArgoCdConnectionRepository repository;

    public ArgoCdIntegrationProvider(ArgoCdConnectionRepository repository) {
        this.repository = repository;
    }

    @Override
    public String id() {
        return "argocd";
    }

    @Override
    public String name() {
        return "ArgoCD";
    }

    @Override
    public String category() {
        return "GitOps";
    }

    @Override
    public String phase() {
        return "Phase 5";
    }

    @Override
    public IntegrationStatusDto getStatus() {
        long count = repository.count();
        boolean configured = count > 0;
        return new IntegrationStatusDto(
                id(),
                name(),
                category(),
                configured ? "CONNECTED" : "AVAILABLE",
                configured,
                phase(),
                configured
                        ? count + " ArgoCD server(s) configured for GitOps application sync & health."
                        : "Ready to connect ArgoCD servers from the ArgoCD page."
        );
    }
}
