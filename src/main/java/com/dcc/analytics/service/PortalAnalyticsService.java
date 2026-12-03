package com.dcc.analytics.service;

import com.dcc.analytics.dto.ApiMonitoringSummaryDto;
import com.dcc.analytics.dto.ApiMonitoringSummaryDto.EndpointStats;
import com.dcc.analytics.dto.ApiMonitoringSummaryDto.RecentApiRequest;
import com.dcc.analytics.dto.ApiMonitoringSummaryDto.StatusCodeCount;
import com.dcc.analytics.dto.PortalAnalyticsSummaryDto;
import com.dcc.analytics.dto.PortalAnalyticsSummaryDto.CountItem;
import com.dcc.analytics.dto.PortalAnalyticsSummaryDto.RecentPortalEvent;
import com.dcc.analytics.dto.PortalAnalyticsSummaryDto.TimelineBucket;
import com.dcc.analytics.dto.PortalApiTelemetryRequest;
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
import java.util.stream.Collectors;

/**
 * Pure in-memory (zero-DB) portal tracker.
 *
 * <p>Two independent ring-buffers:
 * <ol>
 *   <li>{@code events}      — generic page-view / action events (original behaviour)</li>
 *   <li>{@code apiRequests} — structured API request telemetry (new)</li>
 * </ol>
 *
 * <p>Sessions (unique visitors) are counted only from generic events, never from API requests,
 * so a burst of API calls for one user does not inflate the visitor count.
 */
@Service
public class PortalAnalyticsService {

    // -----------------------------------------------------------------------
    // Constants
    // -----------------------------------------------------------------------

    private static final int MAX_EVENTS       = 5_000;
    private static final int MAX_API_REQUESTS = 5_000;
    private static final int MAX_RECENT_RETURNED     = 40;
    private static final int MAX_RECENT_API_RETURNED = 100;
    private static final int MAX_ENDPOINT_KEY_LEN    = 120;
    private static final int MAX_FIELD_LEN           = 160;

    private static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter BUCKET_FMT =
            DateTimeFormatter.ofPattern("HH:mm").withZone(VN_ZONE);

    // -----------------------------------------------------------------------
    // Internal records
    // -----------------------------------------------------------------------

    private record StoredEvent(
            String app,
            String sessionId,
            String userId,
            String event,
            String page,
            String label,
            Instant timestamp
    ) {}

    private record StoredApiRequest(
            String sessionId,
            String requestId,
            String method,
            String endpoint,
            int statusCode,
            boolean success,
            long durationMs,
            String deploymentSite,   // "DC", "DR", or empty
            Instant timestamp
    ) {}

    private static final class BucketAcc {
        long visits;
        long actions;
        long total;
        final Map<String, Long> byEvent = new HashMap<>();
    }

    // -----------------------------------------------------------------------
    // In-memory buffers (separate locks for independent write paths)
    // -----------------------------------------------------------------------

    private final Deque<StoredEvent>      events      = new ArrayDeque<>(MAX_EVENTS);
    private final Deque<StoredApiRequest> apiRequests = new ArrayDeque<>(MAX_API_REQUESTS);

    private final Object eventLock = new Object();
    private final Object apiLock   = new Object();

    // -----------------------------------------------------------------------
    // Collect — generic event (page_view, actions)
    // -----------------------------------------------------------------------

    public void collect(PortalEventRequest request) {
        if (request == null) return;

        String app       = normalize(request.app(),       "wifi-portal");
        String event     = normalize(request.event(),     "page_view");
        String sessionId = normalize(request.sessionId(), "anon-" + UUID.randomUUID().toString().substring(0, 8));
        String userId    = trimOrEmpty(request.userId());
        String page      = normalize(request.page(),      "/");
        String label     = trimOrEmpty(request.label());

        StoredEvent item = new StoredEvent(app, sessionId, userId, event, page, label, Instant.now());
        synchronized (eventLock) {
            if (events.size() >= MAX_EVENTS) events.pollFirst();
            events.addLast(item);
        }
    }

    // -----------------------------------------------------------------------
    // Collect — structured API request telemetry
    // -----------------------------------------------------------------------

    public void collectApiRequest(PortalApiTelemetryRequest req) {
        if (req == null) return;

        // Validate / sanitize — never trust frontend values blindly
        String sessionId = normalize(req.sessionId(), "anon-" + UUID.randomUUID().toString().substring(0, 8));
        String requestId = normalize(req.requestId(), UUID.randomUUID().toString());
        String method    = sanitizeMethod(req.method());
        String endpoint  = sanitizeEndpoint(req.endpoint());
        int    status    = req.statusCode() != null ? Math.max(0, Math.min(req.statusCode(), 999)) : 0;
        boolean success  = req.success() != null ? req.success() : (status >= 200 && status < 400);
        long   duration  = req.durationMs() != null ? Math.max(0, Math.min(req.durationMs(), 300_000L)) : 0;
        String site      = sanitizeSite(req.deploymentSite());

        StoredApiRequest item = new StoredApiRequest(
                sessionId, requestId, method, endpoint, status, success, duration, site, Instant.now()
        );
        synchronized (apiLock) {
            if (apiRequests.size() >= MAX_API_REQUESTS) apiRequests.pollFirst();
            apiRequests.addLast(item);
        }
    }

    // -----------------------------------------------------------------------
    // Summary — generic portal events (original contract, unchanged)
    // -----------------------------------------------------------------------

    public PortalAnalyticsSummaryDto getSummary(String appFilter, int minutes) {
        int windowMinutes = Math.max(1, Math.min(minutes, 1440));
        Instant now          = Instant.now();
        Instant cutoff       = now.minus(windowMinutes, ChronoUnit.MINUTES);
        Instant activeCutoff = now.minus(5, ChronoUnit.MINUTES);
        String  normalizedFilter = trimOrEmpty(appFilter);

        List<StoredEvent> snapshot;
        synchronized (eventLock) {
            snapshot = new ArrayList<>(events);
        }

        Set<String>           allApps         = new TreeSet<>();
        Set<String>           activeUsers5m   = new HashSet<>();
        Set<String>           uniqueSessions  = new HashSet<>();
        Map<String, Long>     eventCounts     = new HashMap<>();
        Map<String, Long>     pageCounts      = new HashMap<>();
        Map<String, Long>     apiCounts       = new HashMap<>();
        Map<Instant, BucketAcc> minuteBuckets = new LinkedHashMap<>();

        int    bucketCount  = Math.min(windowMinutes, 30);
        Instant firstBucket = now.truncatedTo(ChronoUnit.MINUTES).minus(bucketCount - 1L, ChronoUnit.MINUTES);
        for (int i = 0; i < bucketCount; i++) {
            minuteBuckets.put(firstBucket.plus(i, ChronoUnit.MINUTES), new BucketAcc());
        }

        long totalEvents  = 0;
        long totalVisits  = 0;
        long totalActions = 0;
        List<RecentPortalEvent> recent = new ArrayList<>();

        for (int i = snapshot.size() - 1; i >= 0; i--) {
            StoredEvent e = snapshot.get(i);
            allApps.add(e.app());

            if (!normalizedFilter.isEmpty() && !normalizedFilter.equalsIgnoreCase(e.app())) continue;
            if (e.timestamp().isBefore(cutoff)) continue;

            totalEvents++;
            boolean isVisit = "page_view".equalsIgnoreCase(e.event());
            if (isVisit) totalVisits++; else totalActions++;

            String actorKey = e.userId().isEmpty() ? e.sessionId() : e.userId();
            uniqueSessions.add(actorKey);
            if (!e.timestamp().isBefore(activeCutoff)) activeUsers5m.add(actorKey);

            eventCounts.merge(e.event(), 1L, Long::sum);
            pageCounts.merge(e.page(), 1L, Long::sum);
            if ("api_call".equalsIgnoreCase(e.event())
                    || e.label().contains("/api")
                    || e.page().contains("/api")) {
                String apiName = !e.label().isEmpty() ? e.label() : e.page();
                apiCounts.merge(apiName, 1L, Long::sum);
            }

            Instant   bucket = e.timestamp().truncatedTo(ChronoUnit.MINUTES);
            BucketAcc acc    = minuteBuckets.get(bucket);
            if (acc != null) {
                acc.total++;
                if (isVisit) acc.visits++; else acc.actions++;
                acc.byEvent.merge(e.event(), 1L, Long::sum);
            }

            if (recent.size() < MAX_RECENT_RETURNED) {
                recent.add(new RecentPortalEvent(
                        e.app(), e.sessionId(), e.userId(), e.event(),
                        e.page(), e.label(), e.timestamp().toString()
                ));
            }
        }

        List<CountItem>      topEvents = toSortedCounts(eventCounts, 10);
        List<CountItem>      topPages  = toSortedCounts(pageCounts, 10);
        List<CountItem>      topApis   = toSortedCounts(apiCounts, 10);
        List<TimelineBucket> timeline  = minuteBuckets.entrySet().stream()
                .map(entry -> {
                    BucketAcc acc = entry.getValue();
                    String topAction = acc.byEvent.entrySet().stream()
                            .max(Map.Entry.comparingByValue())
                            .map(Map.Entry::getKey)
                            .orElse("");
                    return new TimelineBucket(
                            BUCKET_FMT.format(entry.getKey()),
                            acc.visits, acc.actions, acc.total, topAction
                    );
                })
                .toList();

        return new PortalAnalyticsSummaryDto(
                activeUsers5m.size(), uniqueSessions.size(),
                totalVisits, totalActions, totalEvents,
                new ArrayList<>(allApps),
                topEvents, topPages, topApis, timeline, recent
        );
    }

    // -----------------------------------------------------------------------
    // Summary — API monitoring (new)
    // -----------------------------------------------------------------------

    public ApiMonitoringSummaryDto getApiSummary(int minutes) {
        int     windowMinutes = Math.max(1, Math.min(minutes, 1440));
        Instant cutoff        = Instant.now().minus(windowMinutes, ChronoUnit.MINUTES);

        List<StoredApiRequest> snapshot;
        synchronized (apiLock) {
            snapshot = new ArrayList<>(apiRequests);
        }

        // Work newest-first so recent list is populated correctly
        long   totalRequests    = 0;
        long   successCount     = 0;
        long   failureCount     = 0;
        long   dcRequests       = 0;
        long   drRequests       = 0;
        long   unknownRequests  = 0;
        Set<String> sessions    = new HashSet<>();
        List<Long>  allLatencies = new ArrayList<>();

        // Per-endpoint accumulators: key = "METHOD /endpoint"
        Map<String, EndpointAcc> endpointMap = new LinkedHashMap<>();
        Map<Integer, Long>       statusMap   = new HashMap<>();
        List<RecentApiRequest>   recentList  = new ArrayList<>();

        for (int i = snapshot.size() - 1; i >= 0; i--) {
            StoredApiRequest r = snapshot.get(i);
            if (r.timestamp().isBefore(cutoff)) continue;

            totalRequests++;
            sessions.add(r.sessionId());
            allLatencies.add(r.durationMs());

            if (r.success()) successCount++; else failureCount++;

            if ("DC".equalsIgnoreCase(r.deploymentSite()))        dcRequests++;
            else if ("DR".equalsIgnoreCase(r.deploymentSite()))   drRequests++;
            else                                                   unknownRequests++;

            statusMap.merge(r.statusCode(), 1L, Long::sum);

            String key = r.method() + " " + r.endpoint();
            EndpointAcc acc = endpointMap.computeIfAbsent(key, k -> new EndpointAcc(r.method(), r.endpoint()));
            acc.add(r);

            if (recentList.size() < MAX_RECENT_API_RETURNED) {
                recentList.add(new RecentApiRequest(
                        r.sessionId(), r.requestId(), r.method(), r.endpoint(),
                        r.statusCode(), r.success(), r.durationMs(),
                        r.deploymentSite().isEmpty() ? null : r.deploymentSite(),
                        r.timestamp().toString()
                ));
            }
        }

        double avgLatency = allLatencies.isEmpty() ? 0.0 : allLatencies.stream().mapToLong(Long::longValue).average().orElse(0.0);
        double p95Latency = computeP95(allLatencies);

        List<EndpointStats> topEndpoints = endpointMap.values().stream()
                .sorted(Comparator.comparingLong(EndpointAcc::total).reversed())
                .limit(20)
                .map(EndpointAcc::toDto)
                .toList();

        List<StatusCodeCount> statusCodes = statusMap.entrySet().stream()
                .sorted(Map.Entry.<Integer, Long>comparingByValue(Comparator.reverseOrder()))
                .map(e -> new StatusCodeCount(e.getKey(), e.getValue()))
                .toList();

        return new ApiMonitoringSummaryDto(
                totalRequests, successCount, failureCount,
                sessions.size(),
                round2(avgLatency), round2(p95Latency),
                dcRequests, drRequests, unknownRequests,
                topEndpoints, statusCodes, recentList
        );
    }

    // -----------------------------------------------------------------------
    // Misc helpers
    // -----------------------------------------------------------------------

    public long countRecentInteractions(int seconds) {
        Instant cutoff = Instant.now().minusSeconds(Math.max(1, seconds));
        synchronized (eventLock) {
            long count = 0;
            for (StoredEvent e : events) {
                if (!e.timestamp().isBefore(cutoff)) count++;
            }
            return count;
        }
    }

    public void clear() {
        synchronized (eventLock) { events.clear(); }
        synchronized (apiLock)   { apiRequests.clear(); }
    }

    // -----------------------------------------------------------------------
    // Static helpers
    // -----------------------------------------------------------------------

    private static List<CountItem> toSortedCounts(Map<String, Long> map, int limit) {
        return map.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue(Comparator.reverseOrder())
                        .thenComparing(Map.Entry.comparingByKey()))
                .limit(limit)
                .map(e -> new CountItem(e.getKey(), e.getValue()))
                .toList();
    }

    private static String normalize(String raw, String fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        String trimmed = raw.trim();
        return trimmed.length() > MAX_FIELD_LEN ? trimmed.substring(0, MAX_FIELD_LEN) : trimmed;
    }

    private static String trimOrEmpty(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        return trimmed.length() > MAX_FIELD_LEN ? trimmed.substring(0, MAX_FIELD_LEN) : trimmed;
    }

    private static String sanitizeMethod(String raw) {
        if (raw == null || raw.isBlank()) return "GET";
        String v = raw.trim().toUpperCase();
        return switch (v) {
            case "GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS" -> v;
            default -> "GET";
        };
    }

    private static String sanitizeEndpoint(String raw) {
        if (raw == null || raw.isBlank()) return "/";
        // Strip any accidental query string that slipped through
        String path = raw.split("\\?")[0].trim();
        // Must start with /
        if (!path.startsWith("/")) path = "/" + path;
        return path.length() > MAX_ENDPOINT_KEY_LEN ? path.substring(0, MAX_ENDPOINT_KEY_LEN) : path;
    }

    private static String sanitizeSite(String raw) {
        if (raw == null || raw.isBlank()) return "";
        String v = raw.trim().toUpperCase();
        if ("DC".equals(v) || "DR".equals(v)) return v;
        // Accept any short value literally; ignore long/suspicious ones
        return raw.trim().length() <= 20 ? raw.trim() : "";
    }

    private static double computeP95(List<Long> values) {
        if (values.isEmpty()) return 0.0;
        List<Long> sorted = values.stream().sorted().collect(Collectors.toList());
        int idx = (int) Math.ceil(0.95 * sorted.size()) - 1;
        idx = Math.max(0, Math.min(idx, sorted.size() - 1));
        return sorted.get(idx);
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    // -----------------------------------------------------------------------
    // Per-endpoint accumulator
    // -----------------------------------------------------------------------

    private static final class EndpointAcc {
        final String method;
        final String endpoint;
        long totalRequests;
        long successCount;
        long failureCount;
        long dcRequests;
        long drRequests;
        final List<Long> latencies = new ArrayList<>();

        EndpointAcc(String method, String endpoint) {
            this.method   = method;
            this.endpoint = endpoint;
        }

        void add(StoredApiRequest r) {
            totalRequests++;
            if (r.success()) successCount++; else failureCount++;
            if ("DC".equalsIgnoreCase(r.deploymentSite()))      dcRequests++;
            else if ("DR".equalsIgnoreCase(r.deploymentSite())) drRequests++;
            latencies.add(r.durationMs());
        }

        long total() { return totalRequests; }

        EndpointStats toDto() {
            double avg = latencies.stream().mapToLong(Long::longValue).average().orElse(0.0);
            double p95 = computeP95(latencies);
            return new EndpointStats(
                    method, endpoint,
                    totalRequests, successCount, failureCount,
                    round2(avg), round2(p95),
                    dcRequests, drRequests
            );
        }
    }
}
