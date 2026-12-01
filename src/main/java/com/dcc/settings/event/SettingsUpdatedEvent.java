package com.dcc.settings.event;

import com.dcc.settings.dto.AppSettingsDto;

public record SettingsUpdatedEvent(AppSettingsDto settings) {
}
