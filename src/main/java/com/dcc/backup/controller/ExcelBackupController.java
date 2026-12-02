package com.dcc.backup.controller;

import com.dcc.backup.dto.ExcelImportResultDto;
import com.dcc.backup.service.ExcelBackupService;
import com.dcc.common.api.ApiResponse;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;

@RestController
@RequestMapping({"/api/v1/backup", "/api/backup"})
public class ExcelBackupController {

    private static final MediaType XLSX_MEDIA_TYPE = MediaType.parseMediaType(
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    );

    private final ExcelBackupService service;

    public ExcelBackupController(ExcelBackupService service) {
        this.service = service;
    }

    @GetMapping("/excel")
    public ResponseEntity<byte[]> exportExcel(
            @RequestParam(required = false) String scopes,
            @RequestParam(defaultValue = "true") boolean includeSecrets
    ) {
        Set<String> scopeSet = new LinkedHashSet<>();
        if (scopes != null && !scopes.isBlank()) {
            Arrays.stream(scopes.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .forEach(scopeSet::add);
        }
        byte[] bytes = service.exportExcel(scopeSet, includeSecrets);
        String filename = "dcc-backup-" + LocalDate.now() + ".xlsx";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(XLSX_MEDIA_TYPE);
        headers.setContentDisposition(ContentDisposition.attachment().filename(filename).build());
        return ResponseEntity.ok().headers(headers).body(bytes);
    }

    @PostMapping(value = "/excel/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<ExcelImportResultDto> importExcel(
            @RequestParam("file") MultipartFile file,
            @RequestParam(defaultValue = "false") boolean overwrite
    ) throws IOException {
        return ApiResponse.ok(service.importExcel(file.getInputStream(), overwrite));
    }
}
