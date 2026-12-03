package com.dcc.analytics.dto;

public record PortalEventRequest(
        String app,
        String sessionId,
        String userId,
        String event,
        String page,
        String label
) {
}
