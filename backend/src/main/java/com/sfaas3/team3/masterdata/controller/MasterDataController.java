package com.sfaas3.team3.masterdata.controller;

import com.sfaas3.team3.common.exception.BusinessException;
import com.sfaas3.team3.common.exception.ErrorCode;
import com.sfaas3.team3.masterdata.dto.MasterDataSheetResponse;
import com.sfaas3.team3.masterdata.service.MasterDataQueryService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 기준정보 조회 (interface.md §4 GET /api/master-data/{sheet}, 권한 §5: OPERATOR 이상 = SecurityConfig의 authenticated).
 * 업로드(POST /api/master-data/imports, ADMIN)는 C04 범위라 여기 없다.
 */
@RestController
@RequestMapping("/api/master-data")
public class MasterDataController {

    /** 응답에 요청한 시트 이름(입력값)을 넣지 않는다(ErrorCode 규칙) */
    static final String UNKNOWN_SHEET_MESSAGE = "지원하지 않는 기준정보 시트입니다.";

    private final MasterDataQueryService queryService;

    public MasterDataController(MasterDataQueryService queryService) {
        this.queryService = queryService;
    }

    /** 허용 목록(MasterDataQueryService.API_SHEETS)에 없으면 404 NOT_FOUND. 적재 전이면 200 + 빈 rows */
    @GetMapping("/{sheet}")
    public MasterDataSheetResponse sheet(@PathVariable String sheet) {
        return queryService.findApiSheet(sheet)
                .map(MasterDataSheetResponse::from)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, UNKNOWN_SHEET_MESSAGE));
    }
}
