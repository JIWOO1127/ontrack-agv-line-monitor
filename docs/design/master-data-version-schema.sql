-- [V7로 반영됨, 11/18] 이 파일은 리뷰 기록용 원본이다. 실제 표는 backend/src/main/resources/db/migration/V7__create_master_data_version.sql.
-- 표를 바꾸려면 이 파일이 아니라 새 마이그레이션(V8 이후)을 추가한다(AGENTS.md §6).
-- 기준정보 버전 저장 변경안 (T3-24 C04 Excel 반영) — 사람 리뷰 후 반영 (AGENTS.md §6, §10)
-- Flyway 후보: 리뷰한 사람이 backend/src/main/resources/db/migration/V6__create_master_data_version.sql 로 옮긴다
-- (번호는 그때 마지막 번호 + 1. 이 주석 블록만 뺀다). 여러 번 실행해도 결과가 같다(IF NOT EXISTS).
-- users(V1)를 참조하므로 V1 뒤에 둔다. 테이블 이름에 schema를 붙이지 않는다(search_path를 따름).
--
-- 구현·시험(승인 전에도 이 파일을 직접 실행해 확인한다):
--   JdbcMasterDataVersionStore (MASTER_DATA_LOAD_TO_DB=true일 때 조회·반영 모두 이 표 하나)
--   MasterDataVersionPostgresIntegrationTest (일회용 PostgreSQL, T3_IT_DB_URL), MasterDataDbModeApiTest (Testcontainers, 시험에서만 V900으로 복사)
--
-- 설계: 버전 하나 = 16개 시트 전체 스냅샷 한 행(jsonb, 시트마다 {"sheet","columns","rows"}). 저장된 행은 바꾸지 않는다.
-- 크기: 압축 전 약 230 KB/버전(직접 측정 2026-11-17: 내보내기 xlsx 압축 해제 234,193바이트).
-- 시작 정책: 표가 비었을 때만 시작 JSON을 FILE 버전 1로 넣고, 그 뒤로는 DB 최신 버전을 쓴다(JSON 폴더를 읽지 않음).
-- master_data_row(master-data-schema.sql)는 이 표로 대신하고 앱이 읽지 않는다. 전환 순서: master-data-load.md 10장.
-- 결정 필요: (1) 옛 버전을 몇 개 남길지(지우는 작업은 별도) (2) master_data_row 변경안 철회 확인
--           (3) versions API(master-data-admin.md 3장)의 summary 열을 둘지

CREATE TABLE IF NOT EXISTS master_data_version (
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

-- 원자적 비교·교체(If-Match, JdbcMasterDataVersionStore.INSERT_NEXT와 같음): 지금 최신 버전이 정확히 ?일 때만 ? + 1을 넣는다.
-- 미래·옛 버전이면 0행 → 409. 같은 버전으로 동시에 오면 뒤 트랜잭션은 PRIMARY KEY에서 앞의 커밋을 기다린 뒤 DO NOTHING(0행) → 409.
-- INSERT ... SELECT의 파라미터는 형을 추론하지 못하므로 CAST를 붙인다.
--   INSERT INTO master_data_version (version, applied_at, applied_by, source, file_sha256, data)
--   SELECT CAST(? AS bigint) + 1, CAST(? AS timestamptz), CAST(? AS bigint), CAST(? AS varchar), CAST(? AS char(64)), CAST(? AS jsonb)
--    WHERE COALESCE((SELECT max(version) FROM master_data_version), 0) = CAST(? AS bigint)
--   ON CONFLICT (version) DO NOTHING;
-- 시작 버전 1: INSERT ... VALUES (1, ?, NULL, 'FILE', NULL, ?) ON CONFLICT (version) DO NOTHING;
-- 지금 버전: SELECT version, applied_at, applied_by, source FROM master_data_version ORDER BY version DESC LIMIT 1;
