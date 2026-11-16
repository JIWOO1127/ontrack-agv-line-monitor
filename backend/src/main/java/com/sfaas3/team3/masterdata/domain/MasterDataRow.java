package com.sfaas3.team3.masterdata.domain;

/**
 * DB에 넣을 기준정보 한 행.
 *
 * @param sheetFile JSON 파일 이름 (zones.json)
 * @param sheetName 시트 이름 (구역)
 * @param rowKey    행 식별자 (SheetSpec.keyOf)
 * @param rowNo     rows 안의 순서(1부터)
 * @param dataJson  행 전체를 JSON 객체 문자열로
 */
public record MasterDataRow(String sheetFile, String sheetName, String rowKey, int rowNo, String dataJson) {
}
