package com.sfaas3.team3.masterdata.repository;

import com.sfaas3.team3.masterdata.domain.MasterDataSet;
import java.util.List;
import java.util.Map;

/**
 * 시작 검사를 통과한 기준정보(MasterDataSet)를 메모리에서 읽는다. master_data_row 표가 반영되기 전(load-to-db=false)에 쓴다.
 * 시작 후에는 바뀌지 않으므로(읽기 전용 Map·List) 여러 스레드가 같이 읽어도 된다.
 */
public class CheckedMasterDataReader implements MasterDataReader {

    private final MasterDataSet data;

    /** @param data 검사를 통과한 기준정보. null이면 아무 시트도 적재되지 않은 상태(ontrack.master-data.enabled=false) */
    public CheckedMasterDataReader(MasterDataSet data) {
        this.data = data;
    }

    public static CheckedMasterDataReader empty() {
        return new CheckedMasterDataReader(null);
    }

    @Override
    public List<Map<String, Object>> findRows(String file) {
        if (data == null || !data.has(file)) {
            return List.of();
        }
        return data.rows(file);
    }
}
