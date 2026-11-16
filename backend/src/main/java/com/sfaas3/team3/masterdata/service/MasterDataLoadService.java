package com.sfaas3.team3.masterdata.service;

import com.sfaas3.team3.masterdata.domain.MasterDataRow;
import com.sfaas3.team3.masterdata.domain.MasterDataSet;
import com.sfaas3.team3.masterdata.domain.MasterDataSheets;
import com.sfaas3.team3.masterdata.domain.SheetData;
import com.sfaas3.team3.masterdata.domain.SheetSpec;
import com.sfaas3.team3.masterdata.domain.StoredRow;
import com.sfaas3.team3.masterdata.repository.MasterDataStore;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 검사를 통과한 기준정보를 한 트랜잭션에서 DB에 넣는다. 중간에 실패하면 이번 실행에서 넣은 행은 모두 롤백된다.
 *
 * <p>적재 정책 (docs/design/master-data-load.md 4장):
 * <ul>
 *   <li>DB에 없는 키 → 넣는다. 같은 키·같은 값 → 그대로 둔다. 그래서 같은 JSON으로 여러 번 시작해도 행·키·id가 같다.</li>
 *   <li>같은 키인데 값·순서가 다르거나, DB에만 있는 키 → 덮어쓰기·삭제 정책이 미정(D2)이라 아무것도 쓰지 않고 실패한다.</li>
 * </ul>
 * 차이를 먼저 모두 확인하고 나서 쓰므로, 차이가 있으면 INSERT도 하지 않는다.
 */
@Service
public class MasterDataLoadService {

    private final MasterDataStore store;
    private final JsonMapper mapper = JsonMapper.builder().build();

    public MasterDataLoadService(MasterDataStore store) {
        this.store = store;
    }

    @Transactional
    public LoadResult load(MasterDataSet data) {
        Map<String, List<MasterDataRow>> bySheet = toRows(data);
        Map<String, StoredRow> stored = new HashMap<>();
        for (StoredRow s : store.findAll()) {
            stored.put(id(s.sheetFile(), s.rowKey()), s);
        }

        List<String> differences = new ArrayList<>();
        Map<String, List<MasterDataRow>> toInsert = new LinkedHashMap<>();
        int unchanged = 0;
        for (Map.Entry<String, List<MasterDataRow>> e : bySheet.entrySet()) {
            for (MasterDataRow row : e.getValue()) {
                StoredRow old = stored.remove(id(row.sheetFile(), row.rowKey()));
                if (old == null) {
                    toInsert.computeIfAbsent(e.getKey(), k -> new ArrayList<>()).add(row);
                } else if (old.rowNo() != row.rowNo()) {
                    differences.add(row.sheetFile() + " " + row.rowKey() + ": 순서가 다르다(DB " + old.rowNo() + "행, JSON " + row.rowNo() + "행)");
                } else if (!sameJson(old.dataJson(), row.dataJson())) {
                    differences.add(row.sheetFile() + " " + row.rowKey() + " (" + row.rowNo() + "행): 값이 다르다");
                } else {
                    unchanged++;
                }
            }
        }
        for (StoredRow onlyInDb : stored.values()) {
            differences.add(onlyInDb.sheetFile() + " " + onlyInDb.rowKey() + ": DB에만 있다(JSON에 없음)");
        }
        if (!differences.isEmpty()) {
            throw new MasterDataConflictException(differences);
        }

        int inserted = 0;
        for (Map.Entry<String, List<MasterDataRow>> e : toInsert.entrySet()) {
            store.insert(e.getKey(), e.getValue());
            inserted += e.getValue().size();
        }
        return new LoadResult(inserted, unchanged);
    }

    /** 시트 순서(MasterDataSheets.ALL)대로 행을 만든다. 검사를 통과한 데이터라 키가 모두 있다. */
    private Map<String, List<MasterDataRow>> toRows(MasterDataSet data) {
        Map<String, List<MasterDataRow>> out = new LinkedHashMap<>();
        for (SheetSpec spec : MasterDataSheets.ALL) {
            SheetData sheet = data.sheet(spec.file());
            List<MasterDataRow> rows = new ArrayList<>();
            for (int i = 0; i < sheet.rows().size(); i++) {
                Map<String, Object> row = sheet.rows().get(i);
                String key = spec.keyOf(row);
                if (key == null) {
                    throw new IllegalStateException("검사하지 않은 기준정보: " + spec.file() + " " + (i + 1) + "행 키 없음");
                }
                rows.add(new MasterDataRow(spec.file(), sheet.sheet(), key, i + 1, mapper.writeValueAsString(row)));
            }
            out.put(spec.file(), rows);
        }
        return out;
    }

    /** 열 순서는 보지 않는다(jsonb는 열 순서를 바꿔 저장한다). 숫자 표기는 jsonb가 그대로 돌려준다. */
    private boolean sameJson(String a, String b) {
        JsonNode x = mapper.readTree(a);
        JsonNode y = mapper.readTree(b);
        return x.equals(y);
    }

    private static String id(String file, String key) {
        return file + "\u0000" + key;
    }
}
