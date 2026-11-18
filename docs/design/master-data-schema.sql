-- [철회 제안, T3-24] 이 변경안(master_data_row)은 master-data-version-schema.sql(master_data_version)로 대신한다.
-- 앱은 이 표를 더 이상 읽거나 쓰지 않는다. 전환 순서: docs/design/master-data-load.md 10장. 아래는 기록용으로 남긴다.

-- 기준정보 적재 테이블 변경안 (M7, C04·C05) — 사람 리뷰 후 반영 (AGENTS.md §6, §10)
-- Flyway 후보: 리뷰한 사람이 backend/src/main/resources/db/migration/V?__create_master_data_row.sql 로 옮긴다(이 주석 블록만 뺀다).
-- 설명·적재 정책·결정 필요 항목: docs/design/master-data-load.md. 일회용 DB 검증: (T3-24에서 지움, 버전 표는 MasterDataVersionPostgresIntegrationTest).
-- 여러 번 실행해도 결과가 같다(IF NOT EXISTS). 테이블 이름에 schema를 붙이지 않는다(search_path를 따름).

-- 시트 16개를 한 테이블에 행 단위로 둔다. 행 내용은 JSON 파일의 행(rows[i]) 그대로 jsonb에 넣는다.
-- 시트별 정규 테이블(zones, stations, ...)은 GET API·M8 조회 형태가 정해진 뒤 따로 제안한다(결정 필요 D1).
CREATE TABLE IF NOT EXISTS master_data_row (
    id          bigint       GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    sheet_file  varchar(40)  NOT NULL,   -- JSON 파일 이름 (예: 'zones.json')
    sheet_name  varchar(40)  NOT NULL,   -- 시트 이름 (예: '구역'). 오류·화면 표시용
    row_key     varchar(200) NOT NULL,   -- 행 식별자. 복합 키는 '|'로 잇는다 (예: 'ST-BF-OUT|ST-CHB-1')
    row_no      integer      NOT NULL,   -- JSON rows 안의 순서(1부터)
    data        jsonb        NOT NULL,   -- 행 전체 {열 이름: 값}
    loaded_at   timestamptz  NOT NULL DEFAULT now(),

    -- 대리키(id)를 쓰므로 자연키에 UNIQUE (AGENTS.md §6). 앱은 ON CONFLICT (sheet_file, row_key) DO NOTHING으로 넣는다.
    CONSTRAINT uq_master_data_row_key UNIQUE (sheet_file, row_key),
    -- 같은 시트에서 같은 순서 번호가 두 번 생기지 않는다.
    CONSTRAINT uq_master_data_row_no UNIQUE (sheet_file, row_no),
    CONSTRAINT ck_master_data_row_no CHECK (row_no >= 1),
    CONSTRAINT ck_master_data_row_key CHECK (length(row_key) > 0),
    CONSTRAINT ck_master_data_data CHECK (jsonb_typeof(data) = 'object')
);
