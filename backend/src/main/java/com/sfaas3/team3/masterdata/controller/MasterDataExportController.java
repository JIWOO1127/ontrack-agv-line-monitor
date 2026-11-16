package com.sfaas3.team3.masterdata.controller;

import com.sfaas3.team3.masterdata.service.MasterDataExportService;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** T3-11 제안 경로. SecurityConfig에서 ADMIN 권한을 확인한다. */
@RestController
public class MasterDataExportController {

    private final MasterDataExportService exportService;

    public MasterDataExportController(MasterDataExportService exportService) {
        this.exportService = exportService;
    }

    @GetMapping("/api/master-data/export")
    public ResponseEntity<byte[]> export() {
        byte[] workbook = exportService.export();
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename("ontrack-master-data.xlsx").build().toString())
                .body(workbook);
    }
}
