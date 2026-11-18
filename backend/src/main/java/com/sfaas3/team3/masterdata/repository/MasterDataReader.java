package com.sfaas3.team3.masterdata.repository;

import com.sfaas3.team3.masterdata.domain.MasterDataSet;
import java.util.List;
import java.util.Map;

/**
 * 적재된 기준정보를 읽는 저장소(읽기 전용). REST와 M8이 MasterDataQueryService를 거쳐 이것 하나로 읽는다.
 *
 * <p>구현은 시작 설정에 따라 하나다(MasterDataConfig). 둘 다 버전 저장소(MasterDataVersionStore)이기도 하다.
 * <ul>
 *   <li>ontrack.master-data.load-to-db=true → JdbcMasterDataVersionStore (master_data_version 표의 최신 버전)</li>
 *   <li>false(기본) → InMemoryMasterDataVersionStore (시작 검사를 통과한 JSON을 메모리에, Excel 반영으로 바뀜)</li>
 * </ul>
 * 시험에서는 가짜 구현으로 바꾼다(AGENTS.md §5).
 */
public interface MasterDataReader {

    /**
     * 시트 하나의 행 전체. 시트 순서대로, 행은 {열 이름: 값}(값은 문자열·숫자·null).
     * 적재되지 않은 시트는 빈 목록이다.
     *
     * @param file JSON 파일 이름 (zones.json)
     */
    List<Map<String, Object>> findRows(String file);

    /**
     * 지금 버전 하나에 고정한 읽기. 여러 시트를 읽는 동안 반영이 있어도 모두 같은 버전을 본다(Excel 내보내기).
     * 바뀌지 않는 구현은 자기 자신을 돌려준다.
     */
    default MasterDataReader snapshot() {
        return this;
    }

    /** 이미 읽은 기준정보 묶음 그대로. null이면 아무 시트도 없다 */
    static MasterDataReader of(MasterDataSet data) {
        return file -> data == null || !data.has(file) ? List.of() : data.rows(file);
    }
}
