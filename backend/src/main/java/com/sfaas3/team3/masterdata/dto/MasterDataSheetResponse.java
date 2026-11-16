package com.sfaas3.team3.masterdata.dto;

import com.sfaas3.team3.masterdata.domain.SheetRows;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * GET /api/master-data/{sheet} 응답(제안, 확정 필요: docs/design/master-data-load.md 9.4 Q2).
 * {"sheet":"nodes","sheet_name":"노드","rows":[{열 이름: 값}]}. 행의 열 이름은 시트(JSON 파일)의 열 이름 그대로,
 * 빈 칸은 null 그대로 둔다(키를 빼지 않는다). 기준정보가 적재되지 않았으면 rows는 [].
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record MasterDataSheetResponse(String sheet, String sheetName, List<Map<String, Object>> rows) {

    public static MasterDataSheetResponse from(SheetRows sheet) {
        return new MasterDataSheetResponse(sheet.sheet(), sheet.sheetName(), sheet.rows());
    }
}
