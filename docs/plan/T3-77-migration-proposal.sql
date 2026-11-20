-- T3-77 검토용 DB 변경안. AGENTS.md §10에 따라 운영 마이그레이션 폴더에는 넣지 않는다(사람이 리뷰 후 반영).
-- 파일 이름(가정): V10__add_assignment_reason_stalled.sql
--   V8 = T3-71 변경안(docs/plan/T3-71-V8__add_fms_task_kit_supply.sql), V9 = T3-75(feat/T3-75-agv-stalled) 기준.
--   반영 직전에 main의 마지막 번호를 다시 확인한다.
-- 이유: FMS가 fms/assignment reason으로 REASSIGN_AGV_STALLED를 보낸다(interface.md §3.8, §3.9 4-2).
--   반영 전에는 백엔드 검증은 통과해도 V5의 CHECK에 막혀 DB 모드에서 이 배정 이력이 저장되지 않는다.
-- 기존 행은 바뀌지 않는다(허용 값만 늘린다). 같은 파일을 두 번 돌리지 않게 Flyway 버전으로 관리한다.

ALTER TABLE fms_task_assignment
    DROP CONSTRAINT ck_fms_task_assignment_reason;

ALTER TABLE fms_task_assignment
    ADD CONSTRAINT ck_fms_task_assignment_reason CHECK (reason IN ('NEAREST', 'REASSIGN_CELL_FAULT',
        'REASSIGN_AGV_LOST', 'REASSIGN_AGV_STALLED', 'MANUAL'));
