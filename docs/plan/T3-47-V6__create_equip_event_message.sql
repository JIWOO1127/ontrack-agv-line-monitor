-- [변경안, 승인 전] T3-47 설비 이벤트(equip/{equip_id}/event) 저장 표.
-- 승인되면 backend/src/main/resources/db/migration/V6__create_equip_event_message.sql로 옮긴다(AGENTS.md §10).
-- T3-24 기준정보는 V7로 민다(11/17 결정).
--
-- 규칙 (AGENTS.md §6)
--   - 대리키 id에는 자연키 UNIQUE(msg_id)를 같이 건다.
--   - 시간은 모두 timestamptz.
--   - 같은 메시지가 두 번 와도 1행: 저장 SQL은 ON CONFLICT (msg_id) DO NOTHING.
--
-- 표 이름: equip_event_message (제안)
--   기존 equipment_event(V2)는 "설비 상태가 바뀐 기록"(from_state/to_state 필수, 상태 값 CHECK)이라 쓸 수 없다.
--   이 표는 "설비가 보낸 이벤트 메시지 1건 = 1행"이다. 상태를 바꾸지 않는다.
--   이름이 비슷해 헷갈리지 않게 "_message"를 붙였다. 응답 필드 recent_equip_events와 같은 말(equip_event)을 쓴다.
--
-- 설비 값(equip/{id}/data)은 저장하지 않는다(11/17 결정). 표가 없다.
-- 외래 키를 걸지 않는다: 기존 M8 표(equipment_event 등)와 같다. equip_id·kit_code는 M8이 기준정보로 검사한다.

-- 받은 설비 이벤트 메시지마다 1행. event_type에 없는 필드는 NULL (계약 3.3 표)
CREATE TABLE equip_event_message (
    id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    msg_id      varchar(64) NOT NULL,
    equip_id    varchar(20) NOT NULL,
    event_type  varchar(20) NOT NULL,
    body_no     varchar(32),                   -- JUDGMENT, KIT_CONSUMED
    result      varchar(2),                    -- JUDGMENT: OK / NG
    ng_code     varchar(10),                   -- JUDGMENT NG: NG01~NG07 (공통 코드)
    alarm_code  varchar(20),                   -- FAULT. RECOVER는 늘 NULL(값이 와도 M8이 버린다)
    kit_code    varchar(20),                   -- KIT_CONSUMED, KIT_SUPPLIED (기준정보 키트 시트)
    qty         integer,                       -- KIT_SUPPLIED: 이번에 보충한 수량
    stock       integer,                       -- KIT_*: 사용·보충한 뒤 그 셀에 남은 수량
    ts          timestamptz NOT NULL,          -- 메시지의 ts (설비 DAS 시계). 목록·복구 순서
    received_at timestamptz NOT NULL,          -- 서버가 받은 시각
    CONSTRAINT uq_equip_event_message_msg_id UNIQUE (msg_id),
    CONSTRAINT ck_equip_event_message_type CHECK (
        event_type IN ('JUDGMENT', 'FAULT', 'RECOVER', 'KIT_CONSUMED', 'KIT_SUPPLIED')),
    CONSTRAINT ck_equip_event_message_result CHECK (result IS NULL OR result IN ('OK', 'NG')),
    CONSTRAINT ck_equip_event_message_qty CHECK (qty IS NULL OR qty >= 1),
    CONSTRAINT ck_equip_event_message_stock CHECK (stock IS NULL OR stock >= 0)
);

-- 재시작 복구: 설비마다 ts가 늦은 20개
CREATE INDEX ix_equip_event_message_equip_ts ON equip_event_message (equip_id, ts DESC);

-- 저장 SQL (JdbcTrackingRepository, 참고)
--   INSERT INTO equip_event_message (...) VALUES (...) ON CONFLICT (msg_id) DO NOTHING
-- 복구 SQL (D-043과 같은 방식). 복구 중에는 화면에 보내지 않는다(D-044)
--   SELECT * FROM (
--     SELECT *, row_number() OVER (PARTITION BY equip_id ORDER BY ts DESC, id DESC) AS rn
--     FROM equip_event_message) t
--   WHERE rn <= 20
--   ORDER BY equip_id, ts, id
