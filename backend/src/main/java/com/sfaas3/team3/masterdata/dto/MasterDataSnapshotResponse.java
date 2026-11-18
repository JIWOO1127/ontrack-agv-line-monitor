package com.sfaas3.team3.masterdata.dto;

import com.sfaas3.team3.masterdata.domain.MasterDataSheets;
import com.sfaas3.team3.masterdata.domain.MasterDataVersion;
import com.sfaas3.team3.masterdata.dto.MasterDataImportPreviewResponse.Sheet;
import java.util.List;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * GET /api/master-data/snapshot 응답 (interface.md §4, master-data-admin.md 5장):
 * {"version":13,"applied_at":"…+09:00","sheets":[{"sheet","sheet_name","columns","rows"} × 16]}.
 * sheets는 시트 순서(MasterDataSheets.ALL)대로, 모양은 Excel 검증 응답의 sheets와 같다. version 0이면 sheets는 비어 있다.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record MasterDataSnapshotResponse(long version, String appliedAt, List<Sheet> sheets) {

    public static MasterDataSnapshotResponse from(MasterDataVersion v) {
        List<Sheet> sheets = v.data() == null ? List.of() : MasterDataSheets.ALL.stream()
                .filter(spec -> v.data().has(spec.file()))
                .map(spec -> {
                    var data = v.data().sheet(spec.file());
                    return new Sheet(spec.key(), spec.sheetName(), data.columns(), data.rows());
                })
                .toList();
        return new MasterDataSnapshotResponse(v.version(), KstTime.format(v.appliedAt()), sheets);
    }
}
