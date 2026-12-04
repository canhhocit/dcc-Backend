package com.dcc.logs.dto;

/**
 * Failover/Failback event entry
 */
public record FailoverEventDto(
    String timestamp,
    String hostname,
    String message,
    String eventType  // "FAILOVER" or "FAILBACK" or "WATCHDOG"
) {}
