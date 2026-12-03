package com.dcc.analytics.dto;

/**
 * Structured API request telemetry payload sent by the Wi-Fi portal frontend.
 *
 * <p>Contract rules (never relax these):
 * <ul>
 *   <li>No credentials, tokens, cookies, request bodies or response bodies.</li>
 *   <li>Endpoint is already normalized by the frontend (no raw query params, no raw IDs).</li>
 *   <li>deploymentSite is "DC", "DR", or null — never assumed.</li>
 * </ul>
 */
public record PortalApiTelemetryRequest(
        String sessionId,
        String requestId,
        String method,
        String endpoint,
        Integer statusCode,
        Boolean success,
        Long durationMs,
        String deploymentSite,
        String timestamp
) {
}
