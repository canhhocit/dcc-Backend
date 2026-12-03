package com.dcc.analytics.service;

import com.dcc.analytics.dto.ApiMonitoringSummaryDto;
import com.dcc.analytics.dto.PortalApiTelemetryRequest;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ApiMonitoringServiceTest {

    private PortalAnalyticsService service() {
        return new PortalAnalyticsService();
    }

    @Test
    void emptySummaryOnNoData() {
        ApiMonitoringSummaryDto dto = service().getApiSummary(60);
        assertEquals(0, dto.totalRequests());
        assertEquals(0, dto.uniqueSessions());
        assertEquals(0.0, dto.avgLatencyMs());
        assertEquals(0.0, dto.p95LatencyMs());
        assertTrue(dto.topEndpoints().isEmpty());
        assertTrue(dto.recentRequests().isEmpty());
    }

    @Test
    void countsRequestsAndSessionsSeparately() {
        PortalAnalyticsService svc = service();
        // Two requests from one session
        svc.collectApiRequest(req("s1", "GET", "/api/portal/config", 200, true, 50L, "DC"));
        svc.collectApiRequest(req("s1", "POST", "/api/portal/session", 200, true, 120L, "DC"));
        // One request from second session
        svc.collectApiRequest(req("s2", "GET", "/api/portal/config", 500, false, 300L, "DR"));

        ApiMonitoringSummaryDto dto = svc.getApiSummary(60);

        assertEquals(3, dto.totalRequests());
        assertEquals(2, dto.uniqueSessions()); // s1 and s2 — not 3
        assertEquals(2, dto.successCount());
        assertEquals(1, dto.failureCount());
        assertEquals(2, dto.dcRequests());
        assertEquals(1, dto.drRequests());
        // Top endpoint: GET /api/portal/config (2 hits)
        assertEquals("GET", dto.topEndpoints().get(0).method());
        assertEquals("/api/portal/config", dto.topEndpoints().get(0).endpoint());
        assertEquals(2, dto.topEndpoints().get(0).totalRequests());
        assertEquals(1, dto.topEndpoints().get(0).successCount());
        assertEquals(1, dto.topEndpoints().get(0).failureCount());
    }

    @Test
    void latencyP95IsCorrect() {
        PortalAnalyticsService svc = service();
        // 20 requests with latencies 10..200ms
        for (int i = 1; i <= 20; i++) {
            svc.collectApiRequest(req("s1", "GET", "/api/x", 200, true, (long) i * 10, null));
        }
        ApiMonitoringSummaryDto dto = svc.getApiSummary(60);
        // p95 of 20 items: ceil(0.95*20)=19th item (1-based) → sorted[18] = 190ms
        assertEquals(190.0, dto.p95LatencyMs());
        // avg of 10..200 step 10: sum=2100, avg=105
        assertEquals(105.0, dto.avgLatencyMs());
    }

    @Test
    void apiCallsNeverInflatePageViewSessionCount() {
        PortalAnalyticsService svc = service();
        // No page-view events at all — only API events
        svc.collectApiRequest(req("s1", "GET", "/api/portal/config", 200, true, 10L, null));
        svc.collectApiRequest(req("s2", "GET", "/api/portal/config", 200, true, 10L, null));
        svc.collectApiRequest(req("s3", "GET", "/api/portal/config", 200, true, 10L, null));

        // Page-view unique sessions should be 0 — API requests are separate
        var pageSummary = svc.getSummary(null, 60);
        assertEquals(0, pageSummary.uniqueSessions(),
                "API requests must never inflate page-view session count");
        assertEquals(0, pageSummary.totalEvents());

        // API summary has 3 unique sessions
        assertEquals(3, svc.getApiSummary(60).uniqueSessions());
    }

    @Test
    void clearWipesApiRequestsToo() {
        PortalAnalyticsService svc = service();
        svc.collectApiRequest(req("s1", "GET", "/api/x", 200, true, 10L, "DC"));
        assertEquals(1, svc.getApiSummary(60).totalRequests());
        svc.clear();
        assertEquals(0, svc.getApiSummary(60).totalRequests());
    }

    @Test
    void nullAndMalformedInputsAreSafelyIgnored() {
        PortalAnalyticsService svc = service();
        svc.collectApiRequest(null);
        svc.collectApiRequest(new PortalApiTelemetryRequest(
                null, null, "INVALID_METHOD", null, -999, null, -1L, "UNKNOWN_SITE_VALUE_THAT_IS_TOO_LONG_FOR_FIELD", null
        ));
        // Should not throw; empty summary returned
        ApiMonitoringSummaryDto dto = svc.getApiSummary(60);
        // null input is dropped; malformed is accepted with sanitized values
        assertEquals(1, dto.totalRequests());
    }

    @Test
    void endpointNormalizationPreservedInStorage() {
        PortalAnalyticsService svc = service();
        // Frontend already normalizes before sending; service stores as-is
        svc.collectApiRequest(req("s1", "GET", "/api/users/:id", 200, true, 55L, "DC"));
        svc.collectApiRequest(req("s1", "GET", "/api/users/:id", 200, true, 60L, "DC"));

        var dto = svc.getApiSummary(60);
        assertEquals(1, dto.topEndpoints().size()); // grouped correctly
        assertEquals(2, dto.topEndpoints().get(0).totalRequests());
    }

    // -----------------------------------------------------------------------
    // Builder helper
    // -----------------------------------------------------------------------

    private static PortalApiTelemetryRequest req(
            String sessionId, String method, String endpoint,
            int status, boolean success, Long durationMs, String site
    ) {
        return new PortalApiTelemetryRequest(
                sessionId,
                "req-" + Math.random(),
                method,
                endpoint,
                status,
                success,
                durationMs,
                site,
                java.time.Instant.now().toString()
        );
    }
}
