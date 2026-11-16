package com.sfaas3.team3.masterdata.repository;

import com.sfaas3.team3.masterdata.domain.MasterDataRow;
import com.sfaas3.team3.masterdata.domain.StoredRow;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 시험용 저장소. 트랜잭션은 없다(롤백은 MasterDataPostgresIntegrationTest에서 실제 DB로 확인). */
public class InMemoryMasterDataStore implements MasterDataStore {

    /** (sheet_file, row_key) → 저장된 행. JDBC 구현의 UNIQUE (sheet_file, row_key)와 같은 역할 */
    private final Map<String, StoredRow> rows = new LinkedHashMap<>();
    public final List<String> insertCalls = new ArrayList<>();

    @Override
    public List<StoredRow> findAll() {
        return List.copyOf(rows.values());
    }

    @Override
    public void insert(String sheetFile, List<MasterDataRow> newRows) {
        insertCalls.add(sheetFile);
        for (MasterDataRow r : newRows) {
            rows.putIfAbsent(sheetFile + "\u0000" + r.rowKey(),
                    new StoredRow(sheetFile, r.rowKey(), r.rowNo(), r.dataJson()));
        }
    }

    /** DB 값이 JSON과 달라진 상황을 만든다. */
    public void put(StoredRow row) {
        rows.put(row.sheetFile() + "\u0000" + row.rowKey(), row);
    }

    public int count() {
        return rows.size();
    }
}
