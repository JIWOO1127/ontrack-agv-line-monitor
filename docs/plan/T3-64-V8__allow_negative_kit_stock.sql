-- T3-64 변경안 (승인 전, AGENTS.md §6·§10). 사람이 리뷰한 뒤 backend/src/main/resources/db/migration/ 으로 옮긴다.
--
-- 왜: KIT_CONSUMED·KIT_SUPPLIED의 stock은 생산 시뮬레이터가 계산한 처리 직후 잔량이다.
--     결품을 허용하는 정책에서는 음수가 된다(OpenAPI v0.1.1 KitStock.qty "결품 허용 정책이면 음수").
--     V6(T3-47)의 CHECK (stock IS NULL OR stock >= 0) 때문에 음수 이벤트는 저장에 실패하고 재고·이력·재시작 복원에서 빠진다.
--     애플리케이션 검사(MessageValidator의 stock >= 0)는 T3-64에서 이미 뺐다.
--
-- 무엇을: V6의 stock CHECK만 지운다. 다른 제약(UNIQUE(msg_id), event_type·result·qty CHECK)은 그대로.
--     stock은 정수 열(integer) 그대로이고, KIT_*에서 필수인 것은 애플리케이션 검사가 맡는다(V6와 같은 방식).
--
-- 번호: V6(T3-47 #61)는 이미 적용된 환경이 있어 고치지 않고 새 파일로 바꾼다(AGENTS.md §6).
--     V7은 T3-24 기준정보에 잡아 두었다(V6 머리말, 11/17 결정). 그래서 V8로 둔다. 머지 순서에 따라 번호만 바꾼다.
--
-- 되돌리기: 음수 행이 있으면 다시 걸 수 없다. 되돌릴 일은 없다고 본다(시뮬레이터 계약이 음수를 허용).
--
-- 별도 현재값 테이블: 만들지 않는다. 재시작 복원은 equip_event_message에서 설비·키트별 최신 행
--     (SELECT DISTINCT ON (equip_id, kit_code) ... ORDER BY equip_id, kit_code, ts DESC, id ASC)을 읽어 셀로 합쳐
--     요건을 충족한다(KitStockPostgresTest). 데이터가 많아져 복원이 느려지면 그때 부분 인덱스를 따로 제안한다.

ALTER TABLE equip_event_message
    DROP CONSTRAINT ck_equip_event_message_stock;
