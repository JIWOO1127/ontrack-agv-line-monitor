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
}
