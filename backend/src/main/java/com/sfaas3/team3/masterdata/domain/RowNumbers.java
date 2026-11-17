package com.sfaas3.team3.masterdata.domain;

/**
 * 검사 오류에 적을 행 번호. 검사기는 rows 안의 순서(1부터)로 행을 보고, 오류에는 이것이 돌려준 번호를 쓴다.
 * JSON 파일은 순서 그대로(SEQUENTIAL), Excel 업로드는 실제 Excel 행 번호(머리글 1행, 빈 행 건너뜀)다.
 */
@FunctionalInterface
public interface RowNumbers {

    RowNumbers SEQUENTIAL = (file, index) -> index;

    /**
     * @param file  JSON 파일 이름 (zones.json)
     * @param index rows 안의 순서(1부터)
     * @return 오류에 적을 행 번호
     */
    int of(String file, int index);
}
