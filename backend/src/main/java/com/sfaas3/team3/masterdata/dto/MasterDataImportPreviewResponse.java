package com.sfaas3.team3.masterdata.dto;

import com.sfaas3.team3.masterdata.domain.MasterDataError;
import com.sfaas3.team3.masterdata.domain.MasterDataSheets;
import com.sfaas3.team3.masterdata.domain.SheetData;
import com.sfaas3.team3.masterdata.domain.SheetSpec;
import com.sfaas3.team3.masterdata.service.MasterDataImportInvalidException;
import com.sfaas3.team3.masterdata.service.MasterDataImportService.Preview;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * POST /api/master-data/imports?dry_run=true 응답 (docs/api/master-data-admin.md 3.5).
 * sheets는 읽은 시트를 시트 순서(MasterDataSheets.ALL)대로. 열 이름·값 자료형은 기준정보 JSON과 같다(빈 칸은 null).
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record MasterDataImportPreviewResponse(boolean ok, List<Issue> errors, List<Issue> warnings,
        List<Sheet> sheets, long currentVersion) {

    /** 오류·경고 한 건. sheet = 시트 키(zones), row = 실제 Excel 행 번호(행과 관계없으면 null) */
    public record Issue(String sheet, Integer row, String field, String reason) {

        static Issue from(MasterDataError e) {
            var d = MasterDataImportInvalidException.detail(e);
            return new Issue(d.sheet(), d.row(), d.field(), d.reason());
        }
    }

    /** GET /api/master-data/{sheet}와 같은 sheet·sheet_name에 columns를 더했다 */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Sheet(String sheet, String sheetName, List<String> columns, List<Map<String, Object>> rows) {
    }

    public static MasterDataImportPreviewResponse from(Preview preview) {
        List<Sheet> sheets = MasterDataSheets.ALL.stream()
                .filter(spec -> preview.data().has(spec.file()))
                .map(spec -> sheet(spec, preview.data().sheet(spec.file())))
                .toList();
        return new MasterDataImportPreviewResponse(preview.ok(),
                preview.errors().stream().map(Issue::from).toList(),
                preview.warnings().stream().map(Issue::from).toList(),
                sheets, preview.currentVersion());
    }

    private static Sheet sheet(SheetSpec spec, SheetData data) {
        return new Sheet(spec.key(), spec.sheetName(), data.columns(), data.rows());
    }
}
