package com.sfaas3.team3.masterdata.domain;

/**
 * 기준정보 검사 오류 한 건. 알 수 있는 위치까지만 채운다.
 *
 * @param file   JSON 파일 이름 (예: edges.json). 폴더 자체 오류면 폴더 경로
 * @param sheet  시트 이름 (예: 간선). 파일을 못 읽었으면 null
 * @param row    rows 안의 순서(1부터). 파일 단위 오류면 null. 엑셀 행 번호와는 다를 수 있다(빈 줄을 건너뜀)
 * @param key    행 식별자 (예: D_WH|N_WH). 키를 못 만들면 null
 * @param field  열 이름. 행 전체 오류면 null
 * @param reason 원인
 */
public record MasterDataError(String file, String sheet, Integer row, String key, String field, String reason) {

    public static MasterDataError ofFile(String file, String sheet, String field, String reason) {
        return new MasterDataError(file, sheet, null, null, field, reason);
    }

    /** 로그 한 줄: "edges.json [간선] 3행 (D_X|N_W1) to_node: 없는 값 ..." */
    public String describe() {
        StringBuilder sb = new StringBuilder(file);
        if (sheet != null) {
            sb.append(" [").append(sheet).append(']');
        }
        if (row != null) {
            sb.append(' ').append(row).append("행");
        }
        if (key != null) {
            sb.append(" (").append(key).append(')');
        }
        if (field != null) {
            sb.append(' ').append(field);
        }
        return sb.append(": ").append(reason).toString();
    }
}
