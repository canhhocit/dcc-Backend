package com.dcc.backup.dto;

import java.util.List;
import java.util.Map;

public record ExcelImportResultDto(
        int imported,
        int updated,
        int skipped,
        Map<String, ScopeSummary> details,
        List<String> warnings
) {
    public record ScopeSummary(int imported, int updated, int skipped) {
    }
}
