package com.dcc.cloud.client;

import com.dcc.cloud.dto.CloudConnectionTestResultDto;
import com.dcc.cloud.dto.CloudResourceDto;
import com.dcc.cloud.entity.CloudConnectionEntity;

import java.util.List;

public interface CloudProviderClient {
    CloudConnectionTestResultDto test(String provider, String baseUrl, String projectRef, String token);
    List<CloudResourceDto> listResources(CloudConnectionEntity connection, String token);
    String redeploy(CloudConnectionEntity connection, String resourceId, String token);
    CloudConnectionTestResultDto checkHealth(String healthCheckUrl);
}
