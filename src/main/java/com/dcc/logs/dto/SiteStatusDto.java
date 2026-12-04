package com.dcc.logs.dto;

import java.time.Instant;

/**
 * Site status info (DC/DR)
 */
public record SiteStatusDto(
    String site,              // "DC" or "DR" or "LOCAL"
    String hostname,
    String backendStatus,     // "active" or "inactive"
    String dbReplication,     // "streaming" or "stopped" or "N/A"
    Instant timestamp
) {}
