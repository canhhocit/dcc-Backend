package com.dcc.analytics.dto;

import java.util.List;

public record PortalAnalyticsSummaryDto(
        int activeUsers5m,
        int uniqueSessions,
        long totalEvents,
        List<String> apps,
        List<CountItem> topEvents,
        List<CountItem> topPages,
        List<TimelineBucket> timeline,
        List<RecentPortalEvent> recentEvents
) {
    public record CountItem(String name, long count) {
    }

    public record TimelineBucket(String time, long count) {
    }

    public record RecentPortalEvent(
            String app,
            String sessionId,
            String userId,
            String event,
            String page,
            String label,
            String timestamp
    ) {
    }
}
