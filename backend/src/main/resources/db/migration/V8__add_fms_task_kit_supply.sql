-- T3-71/T3-79: FMS KIT_SUPPLY 작업의 키트 코드와 수량 (interface.md §3.7)
-- 이 V8은 #104에서 빠졌던 파일이다. 같은 내용의 검토용 SQL은 docs/plan/T3-71-V8__add_fms_task_kit_supply.sql에 있었다.
-- 적용 전 확인(2026-11-19 로컬 DB): fms_task의 KIT_SUPPLY 행 0건. 행이 있는 DB는 원본 FMS 정보로 보정한 뒤 적용한다.

ALTER TABLE fms_task
    ADD COLUMN kit_code varchar(20),
    ADD COLUMN qty integer,
    ADD CONSTRAINT ck_fms_task_qty CHECK (qty IS NULL OR qty >= 1),
    ADD CONSTRAINT ck_fms_task_kit_supply_fields
        CHECK (type <> 'KIT_SUPPLY' OR (kit_code IS NOT NULL AND qty IS NOT NULL));
