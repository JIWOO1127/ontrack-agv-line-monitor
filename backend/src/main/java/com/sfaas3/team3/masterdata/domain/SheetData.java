package com.sfaas3.team3.masterdata.domain;

import java.util.List;
import java.util.Map;

/**
 * 기준정보 JSON 파일 하나 ({"sheet", "columns", "rows"}).
 * 행 값은 문자열·숫자(Integer/Long/Double 등)·null 중 하나다(tools/master-data/xlsx2json.py 변환 규칙).
 */
public record SheetData(String file, String sheet, List<String> columns, List<Map<String, Object>> rows) {

    public SheetData {
        columns = List.copyOf(columns);
        rows = List.copyOf(rows); // 행 Map은 읽기 전용으로 만든 것을 받는다(MasterDataFileReader)
    }
}
