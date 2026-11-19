-- [V7로 반영됨, 11/18] 이 파일은 리뷰 기록용 원본이다. 실제 표는 backend/src/main/resources/db/migration/V7__create_master_data_version.sql.
-- 표를 바꾸려면 이 파일이 아니라 새 마이그레이션(V8 이후)을 추가한다(AGENTS.md §6).
-- 기준정보 행 변경 감사 상세 변경안 (T3-24) — 사람 리뷰 후 반영 (AGENTS.md §6, §10)
-- Flyway 후보: master_data_version 변경안이 승인·반영된 뒤 다음 번호의 새 마이그레이션으로 옮긴다.
-- 이 파일은 리뷰용 SQL이며 AI가 backend/src/main/resources/db/migration/에 직접 넣지 않는다.
--
-- Excel IMPORT는 master_data_version의 applied_by/applied_at/source/version만으로 감사 항목을 만들 수 있다.
-- 행 EDIT는 그 버전과 1:1인 이 표에 행위·시트·행 키만 저장한다. 변경 전후 행이나 전체 시트는 중복 저장하지 않는다.
-- JdbcMasterDataVersionStore가 기준정보 버전 INSERT 직후 같은 트랜잭션에서 INSERT한다.

CREATE TABLE IF NOT EXISTS master_data_audit_detail (
    version  bigint       PRIMARY KEY REFERENCES master_data_version (version),
    action   varchar(40)  NOT NULL,
    sheet    varchar(50)  NOT NULL,
    row_key  varchar(255) NOT NULL,

    CONSTRAINT ck_master_data_audit_action CHECK (action IN (
        'MASTER_DATA_ROW_ADD',
        'MASTER_DATA_ROW_UPDATE',
        'MASTER_DATA_ROW_DELETE'
    )),
    CONSTRAINT ck_master_data_audit_sheet_not_blank CHECK (btrim(sheet) <> ''),
    CONSTRAINT ck_master_data_audit_row_key_not_blank CHECK (btrim(row_key) <> '')
);

-- 감사 조회 결합 예시. FILE은 서버 시작 적재이므로 ADMIN 변경 이력에서 제외한다.
-- SELECT v.version, v.applied_at, v.applied_by, v.source, d.action, d.sheet, d.row_key
--   FROM master_data_version v
--   LEFT JOIN master_data_audit_detail d ON d.version = v.version
--  WHERE v.source = 'IMPORT' OR (v.source = 'EDIT' AND d.version IS NOT NULL)
--  ORDER BY v.applied_at DESC, v.version DESC;
