package com.dcc.audit.dto;

import java.time.Instant;

public record AuditLogDto(
        Long id,
        Instant timestamp,
        String action,
        String targetType,
        String targetId,
        String status,
        String message
) {
}
