package com.dcc.cloud.client;

public interface CloudHttpTransport {
    HttpResult get(String url, String bearerToken);
    HttpResult getWithApiKey(String url, String apiKey);
    HttpResult postJson(String url, String bearerToken, String json);

    record HttpResult(int statusCode, String body) {
    }
}
