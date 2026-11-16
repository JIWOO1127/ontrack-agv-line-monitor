package com.sfaas3.team3.masterdata.repository;

import java.util.List;
import java.util.Map;

/**
 * 적재된 기준정보를 읽는 저장소(읽기 전용). REST와 M8이 MasterDataQueryService를 거쳐 이것 하나로 읽는다.
 *
 * <p>구현은 시작 설정에 따라 하나다(MasterDataConfig):
 * <ul>
 *   <li>ontrack.master-data.load-to-db=true → JdbcMasterDataStore (master_data_row 표)</li>
 *   <li>false(기본, 표가 반영되기 전) → CheckedMasterDataReader (시작 검사를 통과한 JSON을 메모리에)</li>
 * </ul>
 * 시험에서는 가짜 구현으로 바꾼다(AGENTS.md §5).
 */
public interface MasterDataReader {

    /**
     * 시트 하나의 행 전체. 시트 순서(row_no)대로, 행은 {열 이름: 값}(값은 문자열·숫자·null).
     * 적재되지 않은 시트는 빈 목록이다.
     *
     * @param file JSON 파일 이름 (zones.json)
     */
    List<Map<String, Object>> findRows(String file);
}
