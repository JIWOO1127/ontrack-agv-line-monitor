-- T3-100 정지 위험 여유시간 이력 (5초마다 1행). docs/api/line-margins.md
-- 규칙 (AGENTS.md §6): 대리키 id + 자연키 UNIQUE(at), timestamptz, 저장 SQL은 ON CONFLICT (at) DO NOTHING
-- at은 5초 칸의 시작 시각이라 실제 계산 시각과 최대 1초 차이가 난다
-- 무한대는 NULL로 두고 margin_state로 구분한다(alert.margin_s와 같은 규칙). 보관 기간 삭제는 아직 없다(하루 17,280행)
-- 승인: 11/21 (작성: AI 초안, 사람 리뷰·승인 뒤 반영)

CREATE TABLE line_margin_sample (
    id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    at            timestamptz NOT NULL,   -- 5초 칸의 시작 시각(…:00, :05, :10 …)
    margin_s      integer,                -- 여유(초, 내림). NUMBER가 아니면 NULL
    margin_state  varchar(12) NOT NULL,   -- NUMBER, CANNOT_CLEAR, NO_RISK, UNKNOWN
    level         varchar(10),            -- 그 순간 열린 LINE_STOP_RISK 단계. 열린 경보가 없으면 NULL
    primary_cause varchar(20),            -- 결정 원인. T_clear = 0이면 NULL
    t_full_s      integer,                -- 아래 넷은 초(반올림). 무한대는 NULL
    t_clear_s     integer,
    eta_agv_s     integer,
    eta_cell_s    integer,
    bf_occupied   integer     NOT NULL,
    CONSTRAINT uq_line_margin_sample_at UNIQUE (at),   -- 기간 조회도 이 인덱스를 쓴다
    CONSTRAINT ck_line_margin_sample_state CHECK (margin_state IN ('NUMBER', 'CANNOT_CLEAR', 'NO_RISK', 'UNKNOWN')),
    CONSTRAINT ck_line_margin_sample_margin CHECK ((margin_state = 'NUMBER') = (margin_s IS NOT NULL)),
    CONSTRAINT ck_line_margin_sample_level CHECK (level IS NULL OR level IN ('WARNING', 'CRITICAL')),
    CONSTRAINT ck_line_margin_sample_cause CHECK (primary_cause IS NULL OR primary_cause IN
        ('CELL_FULL', 'CELL_FAULT', 'KIT_SHORTAGE', 'AGV_SHORTAGE', 'AGV_STALLED', 'AGV_COMM_LOST', 'UNKNOWN')),
    CONSTRAINT ck_line_margin_sample_occupied CHECK (bf_occupied >= 0)
);
