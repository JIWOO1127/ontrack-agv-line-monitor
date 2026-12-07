-- #3 agv_state.order_id 를 varchar(40) 에서 varchar(64) 로 늘린다.
-- 왜: orderId 는 fms_task.task_id(varchar(64)) 와 같은 값인데 이 칸만 40자였다.
--     FMS PARK-STAGE 주문 ID 가 41자가 되면 AGV 상태 저장이 실패했다.
-- 범위: order_id 만 바꾼다. last_node_id 와 65자 이상 처리는 다루지 않는다.
-- 기존 행: 길이만 늘리므로 값은 그대로다.
ALTER TABLE agv_state ALTER COLUMN order_id TYPE varchar(64);
