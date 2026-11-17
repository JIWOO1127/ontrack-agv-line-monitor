package com.sfaas3.team3.masterdata.dto;

import com.sfaas3.team3.masterdata.service.MasterDataImportService.Applied;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * POST /api/master-data/imports 반영 성공: {"version":13,"applied_at":"...+09:00","changed":true}.
 * changed=false면 지금 내용과 같아 새 버전을 만들지 않았고 version·applied_at은 지금 버전이다.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record MasterDataImportAppliedResponse(long version, String appliedAt, boolean changed) {

    public static MasterDataImportAppliedResponse from(Applied applied) {
        return new MasterDataImportAppliedResponse(applied.version(), KstTime.format(applied.appliedAt()),
                applied.changed());
    }
}
