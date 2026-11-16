package com.sfaas3.team3.masterdata.domain;

import java.util.List;
import java.util.Map;

/**
 * 조회한 기준정보 시트 하나.
 *
 * @param sheet     시트 키(파일 이름에서 .json을 뺀 것, URL의 {sheet}): nodes
 * @param sheetName 시트 이름: 노드
 * @param rows      시트 순서대로의 행. 읽기 전용
 */
public record SheetRows(String sheet, String sheetName, List<Map<String, Object>> rows) {

    public SheetRows {
        rows = List.copyOf(rows);
    }
}
