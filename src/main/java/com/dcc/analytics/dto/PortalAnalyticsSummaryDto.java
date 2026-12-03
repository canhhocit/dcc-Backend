package com.dcc.analytics.dto;

import java.util.List;

public record PortalAnalyticsSummaryDto(
        int activeUsers5m,
        int uniqueSessions,
        long totalVisits,
        long totalActions,
        long totalEvents,
        List<String> apps,
        List<CountItem> topEvents,
        List<CountItem> topPages,
        List<CountItem> topApis,
        List<TimelineBucket> timeline,
        List<RecentPortalEvent> recentEvents
) {
    public record CountItem(String name, long count) {
    }

    public record TimelineBucket(
            String time,
            long visits,
            long actions,
            long total,
            String topAction
    ) {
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
