package com.sfaas3.team3.masterdata.domain;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 읽은 기준정보 파일 묶음. 파일 이름 → 내용. 읽지 못한 파일은 들어 있지 않다. */
public final class MasterDataSet {

    private final Map<String, SheetData> sheets;

    public MasterDataSet(Map<String, SheetData> sheets) {
        this.sheets = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(sheets));
    }

    public Set<String> files() {
        return sheets.keySet();
    }

    public boolean has(String file) {
        return sheets.containsKey(file);
    }

    public SheetData sheet(String file) {
        SheetData s = sheets.get(file);
        if (s == null) {
            throw new IllegalArgumentException("읽지 않은 기준정보 파일: " + file);
        }
        return s;
    }

    public List<Map<String, Object>> rows(String file) {
        return sheet(file).rows();
    }

    /**
     * 시트 하나의 행만 바꾼 새 묶음(행 편집 후보). 시트 이름·columns·다른 시트는 그대로다. 이 묶음은 바꾸지 않는다.
     *
     * @throws IllegalArgumentException 읽지 않은 시트
     */
    public MasterDataSet withRows(String file, List<Map<String, Object>> rows) {
        SheetData s = sheet(file);
        Map<String, SheetData> next = new LinkedHashMap<>(sheets);
        next.put(file, new SheetData(s.file(), s.sheet(), s.columns(), rows));
        return new MasterDataSet(next);
    }

    /**
     * 16개 시트의 행이 모두 같은가(버전 저장소의 "같은 내용" 판정). 시트 이름·columns는 보지 않는다:
     * 검사기가 이미 계약과 같은지 확인했다. 숫자 자료형이 다르면(Integer 10과 Double 10.0) 다르다고 본다.
     *
     * @param other null이면 false(기준정보가 적재되지 않은 버전 0)
     */
    public boolean sameRowsAs(MasterDataSet other) {
        if (other == null) {
            return false;
        }
        for (SheetSpec spec : MasterDataSheets.ALL) {
            if (has(spec.file()) != other.has(spec.file())) {
                return false;
            }
            if (has(spec.file()) && !rows(spec.file()).equals(other.rows(spec.file()))) {
                return false;
            }
        }
        return true;
    }
}
