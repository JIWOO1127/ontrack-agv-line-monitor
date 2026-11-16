-- T3-11 투입 계획(S01·M10) 표 — Flyway V4 변경안 (사람 리뷰 전, AGENTS.md §6·§10)
-- 리뷰가 끝나면 backend/src/main/resources/db/migration/V4__create_production_plan.sql로 옮긴다.
-- V3은 M9 경보(PR #24)가 쓴다. 이 파일은 V1(users)만 참조하고 V3에 기대지 않는다.
-- 설명: docs/design/plan-store.md
--
-- 규칙 (AGENTS.md §6)
--   - 대리키 id에는 자연키 UNIQUE를 같이 건다.
--   - 시각(instant)은 timestamptz.
--   - 같은 파일이 두 번(동시에) 와도 한 세트만: 저장소가 INSERT ... ON CONFLICT DO NOTHING을 쓰고 아래 UNIQUE가 막는다.

-- 계획 1건 = 업로드한 CSV 파일 1개 (한 파일 = plan_id 하나, docs/api/plans.md §2)
CREATE TABLE production_plan (
    id          bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    plan_id     varchar(40) NOT NULL,
    -- MQTT plan/released의 version(interface.md §3.6). UNIQUE(plan_id)라서 지금은 항상 1.
    -- 같은 plan_id 새 버전을 받기로 정하면 새 마이그레이션에서 UNIQUE(plan_id, version)로 바꾼다.
    version     integer     NOT NULL DEFAULT 1,
    status      varchar(20) NOT NULL DEFAULT 'VALIDATED',
    -- 올린 파일 바이트 그대로(BOM 포함)의 SHA-256, 소문자 16진수 64자
    file_hash   char(64)    NOT NULL,
    created_by  bigint      NULL REFERENCES users (id),   -- 올린 사용자. 알 수 없으면 NULL
    -- 최초 업로드 시각. 같은 파일을 다시 올려도 바꾸지 않는다. 발행할 때 이 시각의 KST 날짜를 planned_start에 붙인다
    created_at  timestamptz NOT NULL DEFAULT now(),
    released_at timestamptz NULL,

    CONSTRAINT uq_production_plan_plan_id UNIQUE (plan_id),
    CONSTRAINT uq_production_plan_file_hash UNIQUE (file_hash),
    -- URL 경로에 들어간다 (plans.md §2 plan_id 규칙)
    CONSTRAINT ck_production_plan_plan_id CHECK (plan_id ~ '^[A-Za-z0-9_-]{1,40}$'),
    CONSTRAINT ck_production_plan_version CHECK (version >= 1),
    CONSTRAINT ck_production_plan_file_hash CHECK (file_hash ~ '^[0-9a-f]{64}$'),
    -- 이번 통합은 둘만 (plans.md §3). DONE·CANCELLED는 진행률·취소 기능과 함께 새 마이그레이션으로 더한다
    CONSTRAINT ck_production_plan_status CHECK (status IN ('VALIDATED', 'RELEASED')),
    CONSTRAINT ck_production_plan_released CHECK ((status = 'RELEASED') = (released_at IS NOT NULL))
);

-- 목록 GET /api/plans: 최근 업로드가 위 (같은 시각이면 나중에 넣은 것이 위)
CREATE INDEX ix_production_plan_created_at ON production_plan (created_at DESC, id DESC);

-- 계획 행 = CSV 데이터 행 1개
CREATE TABLE production_plan_item (
    id            bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    plan_id       varchar(40) NOT NULL REFERENCES production_plan (plan_id),
    row_no        integer     NOT NULL,        -- CSV 행 번호(헤더 = 1행, plans.md §2.3). 어느 줄에서 왔는지 추적용
    seq           integer     NOT NULL,
    spec         varchar(20) NOT NULL,        -- 기준정보 사양 spec_code. 기준정보가 DB 표가 아니라 FK는 없다(앱이 검증)
    qty           integer     NOT NULL,
    -- CSV의 HH:mm:ss(KST 벽시계 시각, 날짜 없음). 한 시점(instant)이 아니라서 timestamptz가 아니다.
    -- 발행할 때 production_plan.created_at의 KST 날짜를 붙여 +09:00 시각으로 만든다. 빈 값은 NULL
    planned_start time        NULL,
    priority      varchar(10) NOT NULL,        -- CSV 보통 → NORMAL(MQTT 0), 긴급 → URGENT(MQTT 1)
    note          text        NULL,            -- 저장만 한다. 발행 메시지에는 넣지 않는다

    -- seq는 계획 안에서 겹치지 않는다(interface.md §4). 발행은 이 인덱스로 seq 오름차순으로 읽는다
    CONSTRAINT uq_production_plan_item_seq UNIQUE (plan_id, seq),
    CONSTRAINT uq_production_plan_item_row UNIQUE (plan_id, row_no),
    CONSTRAINT ck_production_plan_item_row CHECK (row_no >= 2),
    CONSTRAINT ck_production_plan_item_seq CHECK (seq >= 1),
    CONSTRAINT ck_production_plan_item_qty CHECK (qty >= 1),
    CONSTRAINT ck_production_plan_item_priority CHECK (priority IN ('NORMAL', 'URGENT'))
);
