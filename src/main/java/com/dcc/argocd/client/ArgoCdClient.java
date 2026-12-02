package com.dcc.argocd.client;

import com.dcc.argocd.dto.ArgoCdApplicationDto;
import com.dcc.argocd.dto.ArgoCdSyncResultDto;
import com.dcc.argocd.dto.ArgoCdTestResultDto;

import java.util.List;

public interface ArgoCdClient {

    String createSession(String baseUrl, String username, String password, boolean insecureTls);

    ArgoCdTestResultDto testConnection(String baseUrl, String token, boolean insecureTls);

    List<ArgoCdApplicationDto> listApplications(String baseUrl, String token, boolean insecureTls);

    ArgoCdSyncResultDto syncApplication(String connectionId, String baseUrl, String token, boolean insecureTls, String appName);
}
