package com.dcc.settings.controller;

import com.dcc.common.api.ApiResponse;
import com.dcc.settings.dto.AppSettingsDto;
import com.dcc.settings.service.SettingsService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/settings")
public class SettingsController {

    private final SettingsService settingsService;

    public SettingsController(SettingsService settingsService) {
        this.settingsService = settingsService;
    }

    @GetMapping
    public ApiResponse<AppSettingsDto> getSettings() {
        return ApiResponse.ok(settingsService.getSettings());
    }

    @PutMapping
    public ApiResponse<AppSettingsDto> updateSettings(@Valid @RequestBody AppSettingsDto request) {
        return ApiResponse.ok(settingsService.updateSettings(request));
    }
}
