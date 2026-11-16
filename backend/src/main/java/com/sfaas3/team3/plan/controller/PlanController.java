package com.sfaas3.team3.plan.controller;

import com.sfaas3.team3.auth.domain.LoginUser;
import com.sfaas3.team3.common.exception.RequestValidationException;
import com.sfaas3.team3.plan.dto.PlanListResponse;
import com.sfaas3.team3.plan.dto.PlanResponse;
import com.sfaas3.team3.plan.dto.PlanUploadResponse;
import com.sfaas3.team3.plan.service.PlanQueryService;
import com.sfaas3.team3.plan.service.PlanReleaseService;
import com.sfaas3.team3.plan.service.PlanSaveResult;
import com.sfaas3.team3.plan.service.PlanStorageAvailability;
import com.sfaas3.team3.plan.service.PlanUploadService;
import java.io.IOException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** 관제 요원과 관리자가 투입 계획을 올리고 발행하는 REST API. */
@RestController
@RequestMapping("/api/plans")
public class PlanController {

    private final PlanUploadService uploadService;
    private final PlanQueryService queryService;
    private final PlanReleaseService releaseService;
    private final PlanStorageAvailability storage;

    public PlanController(PlanUploadService uploadService, PlanQueryService queryService,
            PlanReleaseService releaseService, PlanStorageAvailability storage) {
        this.uploadService = uploadService;
        this.queryService = queryService;
        this.releaseService = releaseService;
        this.storage = storage;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<PlanUploadResponse> upload(@RequestPart(value = "file", required = false) MultipartFile file,
            @AuthenticationPrincipal LoginUser user) throws IOException {
        if (file == null) {
            throw new RequestValidationException("file", "투입 계획 CSV 파일이 필요합니다.");
        }
        PlanSaveResult result = uploadService.upload(file.getBytes(), user.id());
        HttpStatus status = result.duplicate() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status).body(PlanUploadResponse.from(result.plan(), result.duplicate()));
    }

    @GetMapping
    public PlanListResponse list() {
        storage.requirePlanTables();
        return queryService.list();
    }

    @PostMapping("/{plan_id}/releases")
    public PlanResponse release(@PathVariable("plan_id") String planId, @AuthenticationPrincipal LoginUser user) {
        storage.requirePlanTables();
        return releaseService.release(planId, user.id());
    }
}
