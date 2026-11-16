-- T3-8 경보·정지 권고(M9) 표 (docs/api/alerts.md, decision D-058).
-- 규칙 (AGENTS.md §6)
--   - 대리키 id에는 자연키 UNIQUE를 같이 건다.
--   - 시간은 모두 timestamptz. 화면에 보일 때만 KST로 바꾼다.
--   - 같은 데이터가 두 번 와도 결과가 같게, 저장소 SQL은 ON CONFLICT를 쓴다.
-- alert: 경보·권고 1건 = 1행(현재 모습, 갱신함). alert_event: 열림·단계 변경·확인·해제 이력(쌓음)

CREATE TABLE alert (
    id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    type        varchar(20) NOT NULL,
    target_kind varchar(10) NOT NULL,          -- ZONE(zone_id), EQUIPMENT(equip_id), AGV(agv_id)
    target      varchar(40) NOT NULL,
    level       varchar(10) NOT NULL,
    status      varchar(10) NOT NULL,
    margin_s    integer,                       -- 정지 권고 여유(초, 내림). 무한대·기본 경보는 NULL
    calc        jsonb,                         -- 정지 권고 계산 값(t_full_s 등). 기본 경보는 NULL
    causes      jsonb       NOT NULL DEFAULT '[]'::jsonb, -- [{code, message}]
    actions     jsonb       NOT NULL DEFAULT '[]'::jsonb,
    opened_at   timestamptz NOT NULL,
    updated_at  timestamptz NOT NULL,
    acked_by    varchar(8),                    -- 확인한 사람 사번. users에 FK를 걸지 않는다(T3-6 표, 사용자가 지워져도 기록은 남김)
    acked_at    timestamptz,
    cleared_at  timestamptz,
    -- 자연키: 같은 종류·대상이 같은 시각에 두 번 열리지 않는다. 저장 SQL이 ON CONFLICT로 이 키를 쓴다
    CONSTRAINT uq_alert UNIQUE (type, target_kind, target, opened_at),
    CONSTRAINT ck_alert_type CHECK (type IN
        ('LINE_STOP_RISK', 'INSPECTION_IDLE', 'LINE_BLOCKED', 'EQUIP_FAULT', 'COMM_LOST', 'INV_TRIP')),
    CONSTRAINT ck_alert_target_kind CHECK (target_kind IN ('ZONE', 'EQUIPMENT', 'AGV')),
    CONSTRAINT ck_alert_level CHECK (level IN ('WARNING', 'CRITICAL')),
    CONSTRAINT ck_alert_status CHECK (status IN ('OPEN', 'ACKED', 'CLEARED')),
    -- 상태와 시각이 어긋나지 않게: 해제됨 ⇔ cleared_at 있음, 확인함이면 acked_at 있음
    CONSTRAINT ck_alert_cleared CHECK ((status = 'CLEARED') = (cleared_at IS NOT NULL)),
    CONSTRAINT ck_alert_acked CHECK (status <> 'ACKED' OR (acked_at IS NOT NULL AND acked_by IS NOT NULL))
);

-- 같은 종류·대상은 열린(해제되지 않은) 것이 하나뿐이다 (D-058 "같은 원인이면 하나를 갱신")
CREATE UNIQUE INDEX uq_alert_active ON alert (type, target_kind, target) WHERE status <> 'CLEARED';
-- 목록: 열린 것 + 최근 해제, updated_at 최신순
CREATE INDEX ix_alert_updated_at ON alert (updated_at DESC);

-- 경보 이력. 1초마다 바뀌는 여유 초는 남기지 않고, 열림·단계 변경·확인·해제만 남긴다(누가·언제)
CREATE TABLE alert_event (
    id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    alert_id   bigint      NOT NULL,
    event_type varchar(20) NOT NULL,
    level      varchar(10) NOT NULL,           -- 이 일이 있은 뒤의 단계
    margin_s   integer,
    actor      varchar(8),                     -- 확인한 사람 사번. 서버가 판정한 일은 NULL
    at         timestamptz NOT NULL,
    CONSTRAINT uq_alert_event UNIQUE (alert_id, event_type, at),
    CONSTRAINT fk_alert_event_alert FOREIGN KEY (alert_id) REFERENCES alert (id),
    CONSTRAINT ck_alert_event_type CHECK (event_type IN ('OPENED', 'LEVEL_CHANGED', 'REOPENED', 'ACKED', 'CLEARED')),
    CONSTRAINT ck_alert_event_level CHECK (level IN ('WARNING', 'CRITICAL'))
);
