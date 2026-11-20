-- T3-75 AGV 진행 없음 경보(AGV_STALLED) 마이그레이션 변경안 — 승인 전, 사람이 V-파일로 반영한다 (AGENTS.md §10)
--
-- 출처: docs/plan/T3-75.md "바꿀 파일" 8번. 코드(AlertType.AGV_STALLED, Alert.sinceAt)는 이 PR에 들어 있다.
-- 왜:
--   1) alert.type 검사 제약(ck_alert_type, V3)에 'AGV_STALLED'가 없어서 반영 전에는 저장이 실패한다.
--   2) 화면이 멈춘 뒤 경과 시간을 계산하도록 멈춤 시작 시각(since_at)을 둔다. 응답 필드 since_at (docs/api/alerts.md).
--      JdbcAlertRepository가 이 컬럼을 읽고 쓰므로, 반영 전에는 모든 경보 저장·조회가 실패한다(JdbcAlertRepositoryTest 5개).
-- 반영: 서지우가 backend/src/main/resources/db/migration/ 에 새 V-파일로 추가한다.
--       번호는 머지 직전에 정한다(#83 V7, T3-71 V8 뒤). V3 파일은 고치지 않는다(§6).
-- 확인: 반영 뒤 gradlew test (JdbcAlertRepositoryTest가 Testcontainers PostgreSQL 17 + Flyway로 저장·조회).

ALTER TABLE alert DROP CONSTRAINT ck_alert_type;

ALTER TABLE alert ADD CONSTRAINT ck_alert_type CHECK (type IN
    ('LINE_STOP_RISK', 'INSPECTION_IDLE', 'LINE_BLOCKED', 'EQUIP_FAULT', 'COMM_LOST', 'INV_TRIP',
     'AGV_STALLED'));

-- 상태가 시작된 시각. AGV_STALLED는 멈춤 시작 시각, 다른 종류는 NULL. 기존 행은 NULL로 남는다
ALTER TABLE alert ADD COLUMN since_at timestamptz;
