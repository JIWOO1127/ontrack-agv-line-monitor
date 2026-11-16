package com.sfaas3.team3.masterdata.service;

import java.util.List;

/**
 * DB에 이미 있는 기준정보가 JSON과 다르다. 덮어쓰기·삭제 정책이 정해지지 않아(docs/design/master-data-load.md 결정 D2)
 * DB를 바꾸지 않고 앱 시작을 멈춘다.
 */
public class MasterDataConflictException extends RuntimeException {

    private static final int SHOWN = 20;

    private final transient List<String> differences;

    public MasterDataConflictException(List<String> differences) {
        super("DB의 기준정보가 JSON과 " + differences.size() + "건 다르다. 덮어쓰기 정책이 정해지지 않아 DB를 바꾸지 않았다"
                + " (docs/design/master-data-load.md D2). "
                + String.join("; ", differences.subList(0, Math.min(SHOWN, differences.size())))
                + (differences.size() > SHOWN ? " … 외 " + (differences.size() - SHOWN) + "건" : ""));
        this.differences = List.copyOf(differences);
    }

    public List<String> differences() {
        return differences;
    }
}
