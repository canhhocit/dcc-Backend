package com.dcc.integration.provider;

import com.dcc.integration.dto.IntegrationStatusDto;

public interface IntegrationProvider {

    String id();

    String name();

    String category();

    String phase();

    IntegrationStatusDto getStatus();
}
