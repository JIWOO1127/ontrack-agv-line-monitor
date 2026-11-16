package com.sfaas3.team3.masterdata.domain;

/** DB에 이미 있는 기준정보 한 행 (master_data_row). dataJson은 DB가 돌려준 JSON 문자열 그대로다. */
public record StoredRow(String sheetFile, String rowKey, int rowNo, String dataJson) {
}
