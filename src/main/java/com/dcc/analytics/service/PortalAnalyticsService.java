package com.dcc.analytics.service;

import com.dcc.analytics.dto.PortalAnalyticsSummaryDto;
import com.dcc.analytics.dto.PortalAnalyticsSummaryDto.CountItem;
import com.dcc.analytics.dto.PortalAnalyticsSummaryDto.RecentPortalEvent;
import com.dcc.analytics.dto.PortalAnalyticsSummaryDto.TimelineBucket;
import com.dcc.analytics.dto.PortalEventRequest;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Pure in-memory (zero-DB) portal behavior tracker.
 * Retains a bounded ring buffer of recent events so disk/SQLite and target portals are never impacted.
 */
@Service
public class PortalAnalyticsService {

    private static final int MAX_EVENTS = 5000;
    private static final int MAX_RECENT_RETURNED = 40;
    private static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter BUCKET_FMT = DateTimeFormatter.ofPattern("HH:mm").withZone(VN_ZONE);

    private record StoredEvent(
            String app,
            String sessionId,
            String userId,
            String event,
            String page,
            String label,
            Instant timestamp
    ) {
    }

    private static final class BucketAcc {
        long visits;
        long actions;
        long total;
        final Map<String, Long> byEvent = new HashMap<>();
    }

    private final Deque<StoredEvent> events = new ArrayDeque<>(MAX_EVENTS);
    private final Object lock = new Object();

    public void collect(PortalEventRequest request) {
        if (request == null) {
            return;
        }
        String app = normalize(request.app(), "wifi-portal");
        String event = normalize(request.event(), "page_view");
        String sessionId = normalize(request.sessionId(), "anon-" + UUID.randomUUID().toString().substring(0, 8));
        String userId = trimOrEmpty(request.userId());
        String page = normalize(request.page(), "/");
        String label = trimOrEmpty(request.label());

        StoredEvent item = new StoredEvent(app, sessionId, userId, event, page, label, Instant.now());
        synchronized (lock) {
            if (events.size() >= MAX_EVENTS) {
                events.pollFirst();
            }
            events.addLast(item);
        }
    }

    public PortalAnalyticsSummaryDto getSummary(String appFilter, int minutes) {
        int windowMinutes = Math.max(1, Math.min(minutes, 1440));
        Instant now = Instant.now();
        Instant cutoff = now.minus(windowMinutes, ChronoUnit.MINUTES);
        Instant activeCutoff = now.minus(5, ChronoUnit.MINUTES);
        String normalizedFilter = trimOrEmpty(appFilter);

        List<StoredEvent> snapshot;
        synchronized (lock) {
            snapshot = new ArrayList<>(events);
        }

        Set<String> allApps = new TreeSet<>();
        Set<String> activeUsers5m = new HashSet<>();
        Set<String> uniqueSessions = new HashSet<>();
        Map<String, Long> eventCounts = new HashMap<>();
        Map<String, Long> pageCounts = new HashMap<>();
        Map<String, Long> apiCounts = new HashMap<>();
        Map<Instant, BucketAcc> minuteBuckets = new LinkedHashMap<>();

        int bucketCount = Math.min(windowMinutes, 30);
        Instant firstBucket = now.truncatedTo(ChronoUnit.MINUTES).minus(bucketCount - 1L, ChronoUnit.MINUTES);
        for (int i = 0; i < bucketCount; i++) {
            minuteBuckets.put(firstBucket.plus(i, ChronoUnit.MINUTES), new BucketAcc());
        }

        long totalEvents = 0;
        long totalVisits = 0;
        long totalActions = 0;
        List<RecentPortalEvent> recent = new ArrayList<>();

        for (int i = snapshot.size() - 1; i >= 0; i--) {
            StoredEvent e = snapshot.get(i);
            allApps.add(e.app());

            if (!normalizedFilter.isEmpty() && !normalizedFilter.equalsIgnoreCase(e.app())) {
                continue;
            }
            if (e.timestamp().isBefore(cutoff)) {
                continue;
            }

            totalEvents++;
            boolean isVisit = "page_view".equalsIgnoreCase(e.event());
            if (isVisit) {
                totalVisits++;
            } else {
                totalActions++;
            }

            String actorKey = e.userId().isEmpty() ? e.sessionId() : e.userId();
            uniqueSessions.add(actorKey);
            if (!e.timestamp().isBefore(activeCutoff)) {
                activeUsers5m.add(actorKey);
            }

            eventCounts.merge(e.event(), 1L, Long::sum);
            pageCounts.merge(e.page(), 1L, Long::sum);
            if ("api_call".equalsIgnoreCase(e.event())
                    || e.label().contains("/api")
                    || e.page().contains("/api")) {
                String apiName = !e.label().isEmpty() ? e.label() : e.page();
                apiCounts.merge(apiName, 1L, Long::sum);
            }

            Instant bucket = e.timestamp().truncatedTo(ChronoUnit.MINUTES);
            BucketAcc acc = minuteBuckets.get(bucket);
            if (acc != null) {
                acc.total++;
                if (isVisit) {
                    acc.visits++;
                } else {
                    acc.actions++;
                }
                acc.byEvent.merge(e.event(), 1L, Long::sum);
            }

            if (recent.size() < MAX_RECENT_RETURNED) {
                recent.add(new RecentPortalEvent(
                        e.app(),
                        e.sessionId(),
                        e.userId(),
                        e.event(),
                        e.page(),
                        e.label(),
                        e.timestamp().toString()
                ));
            }
        }

        List<CountItem> topEvents = toSortedCounts(eventCounts, 10);
        List<CountItem> topPages = toSortedCounts(pageCounts, 10);
        List<CountItem> topApis = toSortedCounts(apiCounts, 10);
        List<TimelineBucket> timeline = minuteBuckets.entrySet().stream()
                .map(entry -> {
                    BucketAcc acc = entry.getValue();
                    String topAction = acc.byEvent.entrySet().stream()
                            .max(Map.Entry.comparingByValue())
                            .map(Map.Entry::getKey)
                            .orElse("");
                    return new TimelineBucket(
                            BUCKET_FMT.format(entry.getKey()),
                            acc.visits,
                            acc.actions,
                            acc.total,
                            topAction
                    );
                })
                .toList();

        return new PortalAnalyticsSummaryDto(
                activeUsers5m.size(),
                uniqueSessions.size(),
                totalVisits,
                totalActions,
                totalEvents,
                new ArrayList<>(allApps),
                topEvents,
                topPages,
                topApis,
                timeline,
                recent
        );
    }

    public long countRecentInteractions(int seconds) {
        Instant cutoff = Instant.now().minusSeconds(Math.max(1, seconds));
        synchronized (lock) {
            long count = 0;
            for (StoredEvent e : events) {
                if (!e.timestamp().isBefore(cutoff)) {
                    count++;
                }
            }
            return count;
        }
    }

    public void clear() {
        synchronized (lock) {
            events.clear();
        }
    }

    private static List<CountItem> toSortedCounts(Map<String, Long> map, int limit) {
        return map.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue(Comparator.reverseOrder())
                        .thenComparing(Map.Entry.comparingByKey()))
                .limit(limit)
                .map(e -> new CountItem(e.getKey(), e.getValue()))
                .toList();
    }

    private static String normalize(String raw, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String trimmed = raw.trim();
        return trimmed.length() > 120 ? trimmed.substring(0, 120) : trimmed;
    }

    private static String trimOrEmpty(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        return trimmed.length() > 160 ? trimmed.substring(0, 160) : trimmed;
    }
}
