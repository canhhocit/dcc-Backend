package com.dcc.cicd.integration;

import com.dcc.cicd.repository.JenkinsConnectionRepository;
import com.dcc.integration.dto.IntegrationStatusDto;
import com.dcc.integration.provider.IntegrationProvider;
import org.springframework.stereotype.Component;

@Component
public class JenkinsIntegrationProvider implements IntegrationProvider {

    private final JenkinsConnectionRepository jenkinsRepository;

    public JenkinsIntegrationProvider(JenkinsConnectionRepository jenkinsRepository) {
        this.jenkinsRepository = jenkinsRepository;
    }

    @Override
    public String id() {
        return "jenkins";
    }

    @Override
    public String name() {
        return "Jenkins";
    }

    @Override
    public String category() {
        return "CI/CD";
    }

    @Override
    public String phase() {
        return "Phase 4";
    }

    @Override
    public IntegrationStatusDto getStatus() {
        long count = jenkinsRepository.count();
        boolean configured = count > 0;
        return new IntegrationStatusDto(
                id(),
                name(),
                category(),
                configured ? "CONNECTED" : "AVAILABLE",
                configured,
                phase(),
                configured
                        ? count + " Jenkins server(s) configured for job builds, console logs, and deploy monitors."
                        : "Ready to connect Jenkins servers from the CI/CD page."
        );
    }
}
