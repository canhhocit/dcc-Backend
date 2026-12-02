package com.dcc.cloud.client;

import com.dcc.common.exception.DccException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

@Component
public class JdkCloudHttpTransport implements CloudHttpTransport {

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(12);
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(REQUEST_TIMEOUT)
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    @Override
    public HttpResult get(String url, String bearerToken) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(validatedUri(url))
                .timeout(REQUEST_TIMEOUT)
                .header("Accept", "application/json")
                .GET();
        if (bearerToken != null && !bearerToken.isBlank()) {
            builder.header("Authorization", "Bearer " + bearerToken);
        }
        return send(builder.build());
    }

    @Override
    public HttpResult getWithApiKey(String url, String apiKey) {
        return send(HttpRequest.newBuilder(validatedUri(url))
                .timeout(REQUEST_TIMEOUT)
                .header("Accept", "application/json")
                .header("apikey", apiKey)
                .header("Authorization", "Bearer " + apiKey)
                .GET()
                .build());
    }

    @Override
    public HttpResult postJson(String url, String bearerToken, String json) {
        return send(HttpRequest.newBuilder(validatedUri(url))
                .timeout(REQUEST_TIMEOUT)
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + bearerToken)
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                .build());
    }

    private HttpResult send(HttpRequest request) {
        try {
            HttpResponse<String> response = httpClient.send(
                    request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)
            );
            return new HttpResult(response.statusCode(), response.body());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new DccException(HttpStatus.BAD_GATEWAY, "CLOUD_REQUEST_INTERRUPTED",
                    "Cloud provider request was interrupted");
        } catch (Exception ex) {
            throw new DccException(HttpStatus.BAD_GATEWAY, "CLOUD_PROVIDER_UNREACHABLE",
                    "Unable to reach cloud provider: " + safeMessage(ex));
        }
    }

    private static URI validatedUri(String raw) {
        try {
            URI uri = URI.create(raw);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getUserInfo() != null || uri.getFragment() != null) {
                throw new IllegalArgumentException("Only HTTPS provider URLs are allowed");
            }
            for (InetAddress address : InetAddress.getAllByName(uri.getHost())) {
                if (address.isAnyLocalAddress() || address.isLoopbackAddress()
                        || address.isLinkLocalAddress() || address.isSiteLocalAddress()
                        || address.isMulticastAddress()) {
                    throw new IllegalArgumentException("Requests to private or local network addresses are not allowed");
                }
            }
            return uri;
        } catch (Exception ex) {
            throw new DccException(HttpStatus.BAD_REQUEST, "INVALID_CLOUD_URL",
                    "Invalid or unsafe cloud URL: " + safeMessage(ex));
        }
    }

    private static String safeMessage(Throwable ex) {
        String message = ex.getMessage();
        return message == null || message.isBlank() ? ex.getClass().getSimpleName() : message;
    }
}
