-- T3-26 FMS task 저장 표. 변경안(docs/plan)을 11/16 서지우 승인 뒤 옮겼다(AGENTS.md §10, decision D-068).
-- V4는 투입 계획(V4__create_production_plan.sql).
-- 규칙 (AGENTS.md §6)
--   - 대리키 id에는 자연키 UNIQUE를 같이 건다.
--   - 시간은 모두 timestamptz.
--   - 같은 메시지가 두 번 와도 결과가 같게, 저장소 SQL은 ON CONFLICT를 쓴다(아래 "저장 SQL" 주석).
-- 상태 표(현재 1행): fms_task / 이력 표(쌓음): fms_task_event, fms_task_assignment
-- 외래 키를 걸지 않는다: 배정(fms_task_assignment)이 task보다 먼저 올 수 있다(FMS가 배정을 먼저 발행).

-- task 1건 = 1행. 화면·복구가 바로 읽는다
CREATE TABLE fms_task (
    id               bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    task_id          varchar(64) NOT NULL,         -- = AGV state orderId (계약 3.9)
    type             varchar(20) NOT NULL,
    status           varchar(20) NOT NULL,         -- 공통 코드 "운송 작업 상태" + 계약의 PLANNED
    body_no          varchar(32),
    plan_id          varchar(40),
    plan_seq         integer,
    spec             varchar(20),
    leg              integer,                      -- 1 BF → 셀, 2 셀 → 검사
    from_station     varchar(20),
    to_station       varchar(20),
    agv_id           varchar(20),                  -- 배정 전이면 비어 있다
    eta_s            integer,
    block_cause      varchar(200),
    revision         bigint      NOT NULL,         -- FMS가 바꿀 때마다 1씩 올림. 작거나 같은 것은 반영하지 않는다
    ts               timestamptz NOT NULL,         -- 마지막으로 반영한 메시지의 시각(FMS 시계)
    received_at      timestamptz NOT NULL,         -- 그 메시지를 받은 서버 시각. 끝난 task 보관 시간(30분)을 이것으로 잰다
    CONSTRAINT uq_fms_task_task_id UNIQUE (task_id),
    CONSTRAINT ck_fms_task_type CHECK (type IN ('BODY_TRANSFER', 'KIT_SUPPLY', 'CHARGE')),
    CONSTRAINT ck_fms_task_status CHECK (status IN ('PLANNED', 'REQUESTED', 'ASSIGNED', 'TO_PICKUP', 'LOADING',
        'TO_DROPOFF', 'UNLOADING', 'COMPLETED', 'BLOCKED', 'FAILED', 'CANCELLED')),
    CONSTRAINT ck_fms_task_revision CHECK (revision >= 1),
    CONSTRAINT ck_fms_task_eta CHECK (eta_s IS NULL OR eta_s >= 0),
    CONSTRAINT ck_fms_task_plan_seq CHECK (plan_seq IS NULL OR plan_seq >= 1),
    CONSTRAINT ck_fms_task_leg CHECK (leg IS NULL OR leg >= 1)
);

-- 재시작 복구: 진행 중인 task 전부 + 최근에 끝난 task
CREATE INDEX ix_fms_task_status_received ON fms_task (status, received_at);

-- 반영한 fms/task 메시지마다 1행 = 상태 변화 이력 (revision마다 1행)
CREATE TABLE fms_task_event (
    id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    msg_id       varchar(64) NOT NULL,
    task_id      varchar(64) NOT NULL,
    revision     bigint      NOT NULL,
    prev_status  varchar(20),                       -- 처음 받은 task면 비어 있다(PLANNED 없이 ASSIGNED로 처음 올 수 있다)
    status       varchar(20) NOT NULL,
    agv_id       varchar(20),
    eta_s        integer,
    block_cause  varchar(200),
    ts           timestamptz NOT NULL,
    received_at  timestamptz NOT NULL,
    CONSTRAINT uq_fms_task_event UNIQUE (task_id, revision),
    CONSTRAINT uq_fms_task_event_msg_id UNIQUE (msg_id),
    CONSTRAINT ck_fms_task_event_revision CHECK (revision >= 1)
);

-- 받은 fms/assignment 메시지마다 1행 = 배정 이력. 복구는 task마다 가장 늦은 ts 1행을 쓴다
CREATE TABLE fms_task_assignment (
    id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    msg_id       varchar(64) NOT NULL,
    task_id      varchar(64) NOT NULL,
    agv_id       varchar(20) NOT NULL,
    prev_agv_id  varchar(20),
    reason       varchar(30) NOT NULL,
    detail       varchar(200),
    ts           timestamptz NOT NULL,
    received_at  timestamptz NOT NULL,
    CONSTRAINT uq_fms_task_assignment_msg_id UNIQUE (msg_id),
    CONSTRAINT ck_fms_task_assignment_reason CHECK (reason IN ('NEAREST', 'REASSIGN_CELL_FAULT',
        'REASSIGN_AGV_LOST', 'MANUAL'))
);

CREATE INDEX ix_fms_task_assignment_task_ts ON fms_task_assignment (task_id, ts DESC);

-- 저장 SQL (JdbcTrackingRepository, 참고)
--   fms_task: INSERT ... ON CONFLICT (task_id) DO UPDATE SET ... WHERE fms_task.revision < EXCLUDED.revision
--             → DB에서도 옛 revision으로 되돌아가지 않는다. 같은 것을 두 번 넣어도 1행
--   fms_task_event: INSERT ... ON CONFLICT DO NOTHING (task_id+revision, msg_id 둘 다 막음)
--   fms_task_assignment: INSERT ... ON CONFLICT (msg_id) DO NOTHING
-- 복구 SQL
--   SELECT * FROM fms_task WHERE status NOT IN ('COMPLETED','CANCELLED','FAILED') OR received_at > :finishedAfter
--   SELECT DISTINCT ON (task_id) * FROM fms_task_assignment
--    WHERE task_id IN (위 task) OR received_at > :finishedAfter   -- task보다 먼저 온 배정도 복구
--    ORDER BY task_id, ts DESC, id DESC
