package com.dcc.integration.controller;

import com.dcc.common.api.ApiResponse;
import com.dcc.integration.dto.IntegrationStatusDto;
import com.dcc.integration.service.IntegrationRegistryService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/integrations")
public class IntegrationController {

    private final IntegrationRegistryService integrationRegistryService;

    public IntegrationController(IntegrationRegistryService integrationRegistryService) {
        this.integrationRegistryService = integrationRegistryService;
    }

    @GetMapping
    public ApiResponse<List<IntegrationStatusDto>> listIntegrations() {
        return ApiResponse.ok(integrationRegistryService.listIntegrations());
    }
}
