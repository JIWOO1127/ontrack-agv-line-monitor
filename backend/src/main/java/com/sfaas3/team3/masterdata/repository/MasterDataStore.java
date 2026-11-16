package com.sfaas3.team3.masterdata.repository;

import com.sfaas3.team3.masterdata.domain.MasterDataRow;
import com.sfaas3.team3.masterdata.domain.StoredRow;
import java.util.List;

/**
 * 기준정보 저장소 (master_data_row 테이블, docs/design/master-data-schema.sql 변경안).
 * 시험에서는 InMemoryMasterDataStore로 바꾼다(AGENTS.md §5 외부 연결은 인터페이스 뒤).
 */
public interface MasterDataStore {

    /** DB에 있는 기준정보 행 전체 */
    List<StoredRow> findAll();

    /** 행을 넣는다. 같은 (sheet_file, row_key)가 이미 있으면 그 행은 건너뛴다(ON CONFLICT DO NOTHING). */
    void insert(String sheetFile, List<MasterDataRow> rows);
}
