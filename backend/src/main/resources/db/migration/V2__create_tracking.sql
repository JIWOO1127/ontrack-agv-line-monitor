-- T3-8 수집·실적(M8) 표.
-- V1은 T3-6 users 표(V1__create_users.sql)다 (decision D-040).
-- 규칙 (AGENTS.md §6)
--   - 대리키 id에는 자연키 UNIQUE를 같이 건다.
--   - 시간은 모두 timestamptz. 화면에 보일 때만 KST로 바꾼다.
--   - 같은 데이터가 두 번 와도 결과가 같게, 저장소 SQL은 ON CONFLICT를 쓴다.
-- 상태 표(현재 1행): work_order, work_order_step, equipment_state, line_state, agv_state
-- 이력 표(쌓음): work_order_event, equipment_event

-- 차량 1대 = 작업지시 1행 (decision D-037)
CREATE TABLE work_order (
    id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    body_no       varchar(32) NOT NULL,
    spec          varchar(20),                 -- 등록(BODY_REGISTERED)보다 STEP이 먼저 오면 비어 있다
    plan_id       varchar(40),
    plan_seq      integer,
    status        varchar(20) NOT NULL,        -- 공통 코드 "작업지시 상태"
    out_of_order  boolean     NOT NULL DEFAULT false, -- 순서 이상이 한 번이라도 있었는가 (D-008)
    registered_at timestamptz,
    completed_at  timestamptz,                 -- OUT END 시각
    updated_at    timestamptz NOT NULL,
    CONSTRAINT uq_work_order_body_no UNIQUE (body_no),
    CONSTRAINT ck_work_order_status CHECK (status IN ('IN_PROGRESS', 'DONE')),
    CONSTRAINT ck_work_order_plan_seq CHECK (plan_seq IS NULL OR plan_seq >= 1)
);

-- 차량 × 공정 1행. 그 공정의 가장 최근 회차 상태 (화면이 바로 읽는다)
CREATE TABLE work_order_step (
    id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    body_no      varchar(32) NOT NULL,
    step_id      varchar(10) NOT NULL,         -- 라우팅 zone_id (IN, M1~M5, BF, S1~S4, Q1~Q3, OUT)
    round        integer     NOT NULL,         -- 지금 회차. 처음 1, NG 뒤 재작업이면 2 (D-030)
    rework_count integer GENERATED ALWAYS AS (round - 1) STORED, -- 재작업 횟수. round에서 계산해 어긋날 수 없다
    last_phase   varchar(10) NOT NULL,         -- 가장 늦은 단계 (END > START > ARRIVE)
    result       varchar(2),                   -- 판정 공정(셀, Q1~Q3) END에만
    ng_code      varchar(10),
    out_of_order boolean     NOT NULL DEFAULT false,
    arrived_at   timestamptz,
    started_at   timestamptz,
    ended_at     timestamptz,
    updated_at   timestamptz NOT NULL,
    CONSTRAINT uq_work_order_step UNIQUE (body_no, step_id),
    CONSTRAINT fk_work_order_step_body FOREIGN KEY (body_no) REFERENCES work_order (body_no),
    CONSTRAINT ck_work_order_step_round CHECK (round >= 1),
    CONSTRAINT ck_work_order_step_phase CHECK (last_phase IN ('ARRIVE', 'START', 'END')),
    CONSTRAINT ck_work_order_step_result CHECK (result IS NULL OR result IN ('OK', 'NG'))
);

-- 받은 차량 이벤트(BODY_REGISTERED, STEP) 전부. 재시작 복구는 이 표를 받은 순서(id)대로 다시 적용한다 (D-043)
CREATE TABLE work_order_event (
    id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    msg_id      varchar(64) NOT NULL,
    event_type  varchar(20) NOT NULL,
    body_no     varchar(32) NOT NULL,
    -- BODY_REGISTERED만
    spec        varchar(20),
    plan_id     varchar(40),
    plan_seq    integer,
    -- STEP만
    step_id     varchar(10),
    phase       varchar(10),
    round       integer,                       -- M8이 계산한 회차
    result      varchar(2),
    ng_code     varchar(10),
    ts          timestamptz NOT NULL,          -- 보낸 쪽이 적은 시각 (일이 일어난 시각)
    received_at timestamptz NOT NULL,          -- M8이 받은 시각
    CONSTRAINT uq_work_order_event_msg_id UNIQUE (msg_id),
    -- 자연키. 등록은 step_id·phase·round가 NULL이라 NULLS NOT DISTINCT로 차량당 1행만 남긴다 (PostgreSQL 15+)
    CONSTRAINT uq_work_order_event_natural UNIQUE NULLS NOT DISTINCT (body_no, event_type, step_id, phase, round),
    CONSTRAINT fk_work_order_event_body FOREIGN KEY (body_no) REFERENCES work_order (body_no),
    CONSTRAINT ck_work_order_event_type CHECK (event_type IN ('BODY_REGISTERED', 'STEP')),
    CONSTRAINT ck_work_order_event_step CHECK (
        (event_type = 'STEP' AND step_id IS NOT NULL AND phase IS NOT NULL AND round >= 1)
        OR (event_type = 'BODY_REGISTERED' AND step_id IS NULL AND phase IS NULL AND round IS NULL)),
    CONSTRAINT ck_work_order_event_phase CHECK (phase IS NULL OR phase IN ('ARRIVE', 'START', 'END')),
    CONSTRAINT ck_work_order_event_result CHECK (result IS NULL OR result IN ('OK', 'NG'))
);

-- 설비 현재 상태 1행
CREATE TABLE equipment_state (
    id               bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    equip_id         varchar(20) NOT NULL,
    state            varchar(10) NOT NULL,     -- COMM_LOST는 M8 판정
    current_body_no  varchar(32),
    alarm_code       varchar(20),
    last_ts          timestamptz NOT NULL,     -- 마지막 메시지의 ts
    last_received_at timestamptz NOT NULL,     -- 마지막으로 받은 시각 (M8)
    state_since      timestamptz NOT NULL,     -- 지금 상태가 시작된 시각 (M8)
    -- 끝난 상태 구간의 누적 시간(ms). 가동률 정의가 바뀌어도 다시 계산할 수 있게 둔다 (D-024)
    run_ms           bigint NOT NULL DEFAULT 0,
    idle_ms          bigint NOT NULL DEFAULT 0,
    stop_ms          bigint NOT NULL DEFAULT 0,
    fault_ms         bigint NOT NULL DEFAULT 0,
    comm_lost_ms     bigint NOT NULL DEFAULT 0,
    CONSTRAINT uq_equipment_state_equip_id UNIQUE (equip_id),
    CONSTRAINT ck_equipment_state_state CHECK (state IN ('RUN', 'IDLE', 'STOP', 'FAULT', 'COMM_LOST')),
    CONSTRAINT ck_equipment_state_ms CHECK (
        run_ms >= 0 AND idle_ms >= 0 AND stop_ms >= 0 AND fault_ms >= 0 AND comm_lost_ms >= 0)
);

-- 설비 상태가 바뀐 기록. 같은 상태가 계속 오면 쌓지 않는다 (D-011)
CREATE TABLE equipment_event (
    id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    equip_id    varchar(20) NOT NULL,
    from_state  varchar(10),                   -- 처음 받은 상태면 NULL
    to_state    varchar(10) NOT NULL,
    at          timestamptz NOT NULL,          -- 메시지면 ts, 통신 끊김이면 M8 판정 시각
    alarm_code  varchar(20),
    CONSTRAINT uq_equipment_event UNIQUE (equip_id, at, to_state),
    CONSTRAINT ck_equipment_event_from CHECK (
        from_state IS NULL OR from_state IN ('RUN', 'IDLE', 'STOP', 'FAULT', 'COMM_LOST')),
    CONSTRAINT ck_equipment_event_to CHECK (to_state IN ('RUN', 'IDLE', 'STOP', 'FAULT', 'COMM_LOST'))
);

-- 라인·BF 현재 상태 1행. 메인 라인은 가볍게 두기로 해서 이력 표는 없다 (11/16 결정)
CREATE TABLE line_state (
    id               bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    zone_id          varchar(10) NOT NULL,
    state            varchar(10) NOT NULL,     -- COMM_LOST는 M8 판정
    occupied         integer,                  -- BF만
    capacity         integer,
    stop_reason      varchar(20),
    last_ts          timestamptz NOT NULL,
    last_received_at timestamptz NOT NULL,
    CONSTRAINT uq_line_state_zone_id UNIQUE (zone_id),
    CONSTRAINT ck_line_state_state CHECK (state IN ('RUN', 'STOP', 'BLOCKED', 'COMM_LOST')),
    CONSTRAINT ck_line_state_occupancy CHECK (
        (occupied IS NULL OR occupied >= 0) AND (capacity IS NULL OR capacity >= 0)
        AND (occupied IS NULL OR capacity IS NULL OR occupied <= capacity))
);

-- AGV 현재 상태 1행. 위치 이력은 남기지 않는다 (D-011, Backlog)
CREATE TABLE agv_state (
    id               bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    agv_id           varchar(20) NOT NULL,     -- VDA 5050 serialNumber
    x                double precision,         -- 위치는 VDA 5050 선택 필드라 비어 있을 수 있다
    y                double precision,
    theta            double precision,
    last_node_id     varchar(40),
    driving          boolean          NOT NULL,
    battery_charge   double precision NOT NULL,
    order_id         varchar(40),
    loads            jsonb            NOT NULL DEFAULT '[]',
    errors           jsonb            NOT NULL DEFAULT '[]',
    comm_lost        boolean          NOT NULL DEFAULT false,
    last_header_id   bigint           NOT NULL,
    last_ts          timestamptz      NOT NULL, -- VDA 5050 timestamp (UTC)
    last_received_at timestamptz      NOT NULL,
    CONSTRAINT uq_agv_state_agv_id UNIQUE (agv_id),
    CONSTRAINT ck_agv_state_battery CHECK (battery_charge >= 0 AND battery_charge <= 100)
);
