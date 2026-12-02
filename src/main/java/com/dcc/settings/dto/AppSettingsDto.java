package com.dcc.settings.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record AppSettingsDto(
        @Min(value = 1, message = "metricsIntervalSeconds must be between 1 and 30")
        @Max(value = 30, message = "metricsIntervalSeconds must be between 1 and 30")
        int metricsIntervalSeconds,

        @Min(value = 10, message = "metricsHistorySize must be between 10 and 300")
        @Max(value = 300, message = "metricsHistorySize must be between 10 and 300")
        int metricsHistorySize,

        @Min(value = 10, message = "defaultLogTail must be between 10 and 2000")
        @Max(value = 2000, message = "defaultLogTail must be between 10 and 2000")
        int defaultLogTail,

        @Min(value = 3, message = "dockerCommandTimeoutSeconds must be between 3 and 120")
        @Max(value = 120, message = "dockerCommandTimeoutSeconds must be between 3 and 120")
        int dockerCommandTimeoutSeconds,

        @NotBlank(message = "dockerCliPath must not be blank")
        @Size(max = 260, message = "dockerCliPath must be at most 260 characters")
        String dockerCliPath,

        @NotBlank(message = "theme must not be blank")
        @Pattern(regexp = "^(dark|light|system)$", message = "theme must be one of: dark, light, system")
        String theme
) {
    public static AppSettingsDto defaults() {
        return new AppSettingsDto(2, 60, 200, 15, "docker", "light");
    }
}
