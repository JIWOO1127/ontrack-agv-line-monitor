package com.sfaas3.team3.masterdata.service;

import com.sfaas3.team3.common.exception.ErrorResponse.SheetRowErrorDetail;
import com.sfaas3.team3.masterdata.domain.MasterDataError;
import com.sfaas3.team3.masterdata.domain.MasterDataSheets;
import java.util.List;

/** Excel 반영 요청의 기준정보 검증 실패. 400 VALIDATION_ERROR, errors[{sheet, row, field, reason}] */
public class MasterDataImportInvalidException extends RuntimeException {

    private final transient List<SheetRowErrorDetail> errors;

    public MasterDataImportInvalidException(List<MasterDataError> errors) {
        super("기준정보 검증에 실패했습니다. 오류 " + errors.size() + "건");
        this.errors = errors.stream().map(MasterDataImportInvalidException::detail).toList();
    }

    public List<SheetRowErrorDetail> errors() {
        return errors;
    }

    /** sheet는 시트 키(zones). 기준정보 시트가 아니면 Excel 시트 이름 그대로 */
    public static SheetRowErrorDetail detail(MasterDataError e) {
        String sheet = e.file() == null ? e.sheet()
                : MasterDataSheets.of(e.file()).map(s -> s.key()).orElse(e.sheet());
        return new SheetRowErrorDetail(sheet, e.row(), e.field(), e.reason());
    }
}
