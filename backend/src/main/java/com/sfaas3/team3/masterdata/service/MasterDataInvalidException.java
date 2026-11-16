package com.sfaas3.team3.masterdata.service;

import com.sfaas3.team3.masterdata.domain.MasterDataError;
import java.nio.file.Path;
import java.util.List;

/** 기준정보 검사 실패. 앱 시작을 멈춘다(기능 명세서 v2 C04 "없거나 틀리면 시스템을 시작하지 않음"). */
public class MasterDataInvalidException extends RuntimeException {

    private final transient List<MasterDataError> errors;

    public MasterDataInvalidException(Path dir, List<MasterDataError> errors) {
        super("기준정보 검사 실패: 오류 " + errors.size() + "건 (폴더 " + dir.toAbsolutePath().normalize()
                + "). 첫 오류: " + errors.get(0).describe() + " — 전체 목록은 바로 위 ERROR 로그");
        this.errors = List.copyOf(errors);
    }

    public List<MasterDataError> errors() {
        return errors;
    }
}
