package com.dcc.analytics.service;

import com.dcc.analytics.dto.PortalAnalyticsSummaryDto;
import com.dcc.analytics.dto.PortalEventRequest;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PortalAnalyticsServiceTest {

    @Test
    void aggregatesActiveUsersEventsPagesInMemoryAndClearsCleanly() {
        PortalAnalyticsService service = new PortalAnalyticsService();
        service.collect(new PortalEventRequest("wifi-portal", "s1", "u1", "page_view", "/home", "Home"));
        service.collect(new PortalEventRequest("wifi-portal", "s1", "u1", "click_connect", "/home", "Connect WiFi"));
        service.collect(new PortalEventRequest("wifi-portal", "s2", "", "page_view", "/login", "Login"));
        service.collect(new PortalEventRequest("other-app", "s3", "u3", "page_view", "/dashboard", "Dash"));

        PortalAnalyticsSummaryDto wifi = service.getSummary("wifi-portal", 60);
        assertEquals(2, wifi.activeUsers5m());
        assertEquals(2, wifi.uniqueSessions());
        assertEquals(2, wifi.totalVisits());
        assertEquals(1, wifi.totalActions());
        assertEquals(3, wifi.totalEvents());
        assertEquals(2, wifi.apps().size());
        assertEquals("page_view", wifi.topEvents().get(0).name());
        assertEquals(2, wifi.topEvents().get(0).count());
        assertEquals("/home", wifi.topPages().get(0).name());
        assertEquals(2, wifi.topPages().get(0).count());

        service.clear();
        PortalAnalyticsSummaryDto afterClear = service.getSummary(null, 60);
        assertEquals(0, afterClear.totalEvents());
        assertTrue(afterClear.recentEvents().isEmpty());
    }
}
