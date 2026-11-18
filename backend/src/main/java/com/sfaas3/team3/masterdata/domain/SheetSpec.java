package com.sfaas3.team3.masterdata.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 시트 하나의 행 식별 규칙.
 *
 * @param file          JSON 파일 이름
 * @param sheetName     시트 이름. tools/master-data/xlsx2json.py의 SHEETS 표와 같아야 한다
 * @param keyColumns    행 식별자 열. 여러 개면 복합 키이고 값을 '|'로 잇는다
 * @param unorderedPair 두 열의 순서를 따지지 않는다(양방향 간선: A→B와 B→A는 같은 간선). 정렬해서 잇는다
 * @param confirmed     키를 tools/master-data/test_master_data.py가 이미 검사하는가. false면 이번 작업의 제안 키다
 */
public record SheetSpec(String file, String sheetName, List<String> keyColumns, boolean unorderedPair, boolean confirmed) {

    public SheetSpec {
        keyColumns = List.copyOf(keyColumns);
        if (unorderedPair && keyColumns.size() != 2) {
            throw new IllegalArgumentException("unorderedPair는 열 2개만: " + file);
        }
    }

    static SheetSpec confirmed(String file, String sheetName, String... keys) {
        return new SheetSpec(file, sheetName, List.of(keys), false, true);
    }

    static SheetSpec proposed(String file, String sheetName, String... keys) {
        return new SheetSpec(file, sheetName, List.of(keys), false, false);
    }

    static SheetSpec proposedPair(String file, String sheetName, String a, String b) {
        return new SheetSpec(file, sheetName, List.of(a, b), true, false);
    }

    /** 시트 키: 파일 이름에서 .json을 뺀 것 (URL의 {sheet}, API 응답의 sheet). 예: zones */
    public String key() {
        return file.endsWith(".json") ? file.substring(0, file.length() - ".json".length()) : file;
    }

    /**
     * 행 식별자. 키 열 중 하나라도 비었거나 문자열·정수가 아니면 null(검사기가 "값이 없다" 오류를 낸다).
     */
    public String keyOf(Map<String, Object> row) {
        List<String> parts = new ArrayList<>();
        for (String col : keyColumns) {
            String part = keyPart(row.get(col));
            if (part == null) {
                return null;
            }
            parts.add(part);
        }
        if (unorderedPair) {
            parts.sort(String::compareTo);
        }
        return String.join("|", parts);
    }

    private static String keyPart(Object value) {
        if (value instanceof String s) {
            return s.isBlank() ? null : s;
        }
        if (value instanceof Integer || value instanceof Long) {
            return value.toString();
        }
        return null;
    }
}
