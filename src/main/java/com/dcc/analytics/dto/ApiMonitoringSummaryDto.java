package com.dcc.analytics.dto;

import java.util.List;

/**
 * Aggregated API monitoring metrics derived from in-memory API request events.
 * No persistence — all data is lost on restart.
 */
public record ApiMonitoringSummaryDto(
        long totalRequests,
        long successCount,
        long failureCount,
        int uniqueSessions,
        double avgLatencyMs,
        double p95LatencyMs,
        long dcRequests,
        long drRequests,
        long unknownSiteRequests,
        List<EndpointStats> topEndpoints,
        List<StatusCodeCount> statusCodes,
        List<RecentApiRequest> recentRequests
) {

    public record EndpointStats(
            String method,
            String endpoint,
            long totalRequests,
            long successCount,
            long failureCount,
            double avgLatencyMs,
            double p95LatencyMs,
            long dcRequests,
            long drRequests
    ) {
    }

    public record StatusCodeCount(
            int statusCode,
            long count
    ) {
    }

    public record RecentApiRequest(
            String sessionId,
            String requestId,
            String method,
            String endpoint,
            int statusCode,
            boolean success,
            long durationMs,
            String deploymentSite,
            String timestamp
    ) {
    }
}
