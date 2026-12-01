package com.dcc.common.api;

import java.util.Map;

public record ApiError(
        String code,
        String message,
        Map<String, Object> details
) {
    public ApiError {
        details = details == null ? Map.of() : Map.copyOf(details);
    }

    public ApiError(String code, String message) {
        this(code, message, Map.of());
    }
}
