package com.sfaas3.team3.masterdata.service;

import com.sfaas3.team3.masterdata.domain.MasterDataError;
import com.sfaas3.team3.masterdata.domain.MasterDataSet;
import java.util.List;

/** 검사 결과. errors가 비어 있을 때만 data를 적재한다. */
public record MasterDataCheck(MasterDataSet data, List<MasterDataError> errors) {

    public MasterDataCheck {
        errors = List.copyOf(errors);
    }

    public boolean ok() {
        return errors.isEmpty();
    }
}
