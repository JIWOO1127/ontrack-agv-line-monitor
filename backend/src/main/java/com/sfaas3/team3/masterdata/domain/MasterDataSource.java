package com.sfaas3.team3.masterdata.domain;

/** 기준정보 버전이 어디서 왔는가 (master_data_version.source, master-data-admin.md 3장 versions) */
public enum MasterDataSource {
    /** 서버 시작 때 기준정보 JSON 폴더 */
    FILE,
    /** Excel 업로드 반영 (POST /api/master-data/imports) */
    IMPORT,
    /** 행 단위 편집. 지금은 설비·AGV 행 삭제(DELETE /api/master-data/{sheet}/rows/{id})만 */
    EDIT
}
