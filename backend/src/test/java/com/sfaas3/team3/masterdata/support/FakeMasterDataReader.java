package com.sfaas3.team3.masterdata.support;

import com.sfaas3.team3.masterdata.domain.MasterDataSet;
import com.sfaas3.team3.masterdata.repository.MasterDataFileReader;
import com.sfaas3.team3.masterdata.repository.MasterDataReader;
import com.sfaas3.team3.masterdata.service.MasterDataCheck;
import com.sfaas3.team3.masterdata.service.MasterDataValidator;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 시험용 기준정보 읽기 저장소(AGENTS.md §5 가짜 구현). 시트별 행을 메모리에 두고, 시험마다 행을 고치거나 비운다.
 * 행 Map은 고칠 수 있는 복사본이라 원본(실제 JSON)에 영향이 없다.
 */
public class FakeMasterDataReader implements MasterDataReader {

    private final Map<String, List<Map<String, Object>>> sheets = new HashMap<>();

    /** 아무 시트도 적재되지 않은 상태 */
    public static FakeMasterDataReader empty() {
        return new FakeMasterDataReader();
    }

    /** 저장소의 실제 기준정보 JSON(검사 통과본) 16개 시트 */
    public static FakeMasterDataReader real() {
        return of(MasterDataFixture.REAL_DIR);
    }

    /** 폴더의 기준정보 JSON(검사 통과본). 새 단방향 지도(master-data-loop) 시험용 (T3-109) */
    public static FakeMasterDataReader of(java.nio.file.Path dir) {
        MasterDataCheck check = new MasterDataValidator(new MasterDataFileReader()).check(dir);
        if (!check.ok()) {
            throw new IllegalStateException(dir + " 기준정보 JSON 검사 실패: " + check.errors());
        }
        FakeMasterDataReader reader = new FakeMasterDataReader();
        MasterDataSet data = check.data();
        for (String file : data.files()) {
            List<Map<String, Object>> rows = new ArrayList<>();
            data.rows(file).forEach(r -> rows.add(new LinkedHashMap<>(r)));
            reader.sheets.put(file, rows);
        }
        return reader;
    }

    public FakeMasterDataReader put(String file, List<Map<String, Object>> rows) {
        sheets.put(file, new ArrayList<>(rows));
        return this;
    }

    /** file의 행 중 column 값이 value인 첫 행을 고친다 */
    public FakeMasterDataReader editRow(String file, String column, Object value, Consumer<Map<String, Object>> change) {
        Map<String, Object> row = sheets.get(file).stream()
                .filter(r -> value.equals(r.get(column)))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(file + "에 " + column + "=" + value + " 행이 없다"));
        change.accept(row);
        return this;
    }

    public FakeMasterDataReader addRow(String file, Map<String, Object> row) {
        sheets.get(file).add(new LinkedHashMap<>(row));
        return this;
    }

    public FakeMasterDataReader removeRows(String file, String column, Object value) {
        sheets.get(file).removeIf(r -> value.equals(r.get(column)));
        return this;
    }

    @Override
    public List<Map<String, Object>> findRows(String file) {
        return List.copyOf(sheets.getOrDefault(file, List.of()));
    }
}
