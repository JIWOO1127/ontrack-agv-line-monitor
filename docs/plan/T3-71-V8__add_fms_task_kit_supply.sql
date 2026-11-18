-- T3-71 검토용 DB 변경안. AGENTS.md §10에 따라 운영 마이그레이션 폴더에는 아직 넣지 않는다.
-- #83의 V7이 main에 합쳐진 뒤 번호가 V8인지 머지 직전에 다시 확인한다.
-- 적용 전 기존 KIT_SUPPLY 행을 확인한다. 이전 수신기는 kit_code/qty를 버렸으므로,
-- 이 행들이 있으면 원본 FMS 정보로 보정하는 별도 검토가 필요하다. 임의 기본값을 채우지 않는다.
-- SELECT task_id FROM fms_task WHERE type = 'KIT_SUPPLY';

ALTER TABLE fms_task
    ADD COLUMN kit_code varchar(20),
    ADD COLUMN qty integer,
    ADD CONSTRAINT ck_fms_task_qty CHECK (qty IS NULL OR qty >= 1),
    ADD CONSTRAINT ck_fms_task_kit_supply_fields
        CHECK (type <> 'KIT_SUPPLY' OR (kit_code IS NOT NULL AND qty IS NOT NULL));
