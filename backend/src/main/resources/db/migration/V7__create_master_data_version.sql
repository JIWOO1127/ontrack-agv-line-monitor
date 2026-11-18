-- T3-24 기준정보 버전 저장 표 두 개. 11/18 서지우 승인 뒤 옮겼다(AGENTS.md §10).
-- 원본(리뷰용 SQL): docs/design/master-data-version-schema.sql, docs/design/master-data-audit-schema.sql
--   열·제약은 원본 그대로. V1~V6과 같게 IF NOT EXISTS는 뺐다(Flyway가 한 번만 실행한다).
--
-- 규칙 (AGENTS.md §6)
--   - 자연키 version이 PRIMARY KEY다. 대리키 id를 두지 않는다.
--   - 시간은 timestamptz.
--   - 같은 업로드가 두 번 와도 결과가 같다: 내용이 지금 버전과 같으면 새 행을 만들지 않는다(changed:false).
--   - 같은 버전으로 동시에 반영하면 INSERT ... ON CONFLICT (version) DO NOTHING → 0행 → 409.
--
-- 앱: JdbcMasterDataVersionStore (ontrack.master-data.load-to-db=true일 때 조회·반영 모두 이 표).
-- 시작 정책: 표가 비었을 때만 시작 JSON을 FILE 버전 1로 넣고, 그 뒤로는 DB 최신 버전을 쓴다(JSON 폴더를 읽지 않음).

-- 버전 하나 = 16개 시트 전체 스냅샷 한 행(jsonb, 시트마다 {"sheet","columns","rows"}). 저장된 행은 바꾸지 않는다.
CREATE TABLE master_data_version (
    version      bigint       PRIMARY KEY,               -- 1 = 시작 JSON, 반영마다 1씩. 자연키이므로 대리키를 두지 않는다
    applied_at   timestamptz  NOT NULL DEFAULT now(),
    applied_by   bigint       NULL REFERENCES users (id), -- NULL = 시작 JSON 적재(FILE)
    source       varchar(10)  NOT NULL,                   -- FILE / IMPORT / EDIT (master-data-admin.md 3장 versions)
    file_sha256  char(64)     NULL,                       -- IMPORT일 때 올린 파일 해시(감사·중복 확인용)
    data         jsonb        NOT NULL,                   -- {"zones.json": {"sheet","columns","rows"}, ...} 16개

    CONSTRAINT ck_master_data_version_positive CHECK (version >= 1),
    CONSTRAINT ck_master_data_version_source CHECK (source IN ('FILE', 'IMPORT', 'EDIT')),
    CONSTRAINT ck_master_data_version_data CHECK (jsonb_typeof(data) = 'object')
);

-- 행 EDIT(행 삭제 등)의 감사 상세. 그 버전과 1:1. 행위·시트·행 키만 저장한다(변경 전후 행은 중복 저장하지 않음).
-- JdbcMasterDataVersionStore가 버전 INSERT 직후 같은 트랜잭션에서 INSERT한다. Excel IMPORT는 이 표에 쓰지 않는다.
CREATE TABLE master_data_audit_detail (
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
