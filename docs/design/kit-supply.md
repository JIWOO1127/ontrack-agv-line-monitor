# KIT_SUPPLY 완료 수신과 생산 재고 보충

2026-11-18. 예림님 DM과 [FMS PR #86](https://github.com/sfaas3-team3/sfaas3-team3/pull/86)의 FmsMessages·Task·FmsMqttHandler 코드를 대조한 시뮬레이터 연동 명세다. FMS 코드는 수정하지 않는다. 공급 작업 생성·부품 AGV 배정·공급량 결정은 FMS 담당이다.

## 실제 입력

토픽 `ontrack/v1/fms/task`. 별도 개발용 설정 파일이나 활성화 옵션 없이 받는다.

| 필드 | 수신 조건 |
|---|---|
| task_id | 비어 있지 않은 문자열. 멱등 키 |
| type | KIT_SUPPLY |
| status | COMPLETED일 때만 재고 반영 |
| to_station | 기준정보의 부품 AGV 키트 하역 스테이션 |
| kit_code | 해당 zone_id와 inventory_policy에 등록된 조합 |
| qty | FMS가 보낸 양의 정수(1~2147483647). bool/문자열/소수 거절 |
| body_no, plan_id, plan_seq, unit, leg | 이 작업에는 필요 없음. FMS는 차량·계획·leg를 null로 보낼 수 있음 |
| revision, msg_id, ts 등 | 기존 task 공통 필드. 생산 보충 멱등 기준은 task_id/status |

```json
{"msg_id":"kit-supply-1","ts":"2026-11-18T18:30:00+09:00","task_id":"SUP-S2-KIT-S2-1794994200000","type":"KIT_SUPPLY","status":"COMPLETED","from_station":"ST-KT","to_station":"ST-S2-S","kit_code":"KIT-S2","qty":5,"body_no":null,"plan_id":null,"plan_seq":null,"unit":null,"leg":null,"agv_id":"AGV-P01","revision":7}
```

FMS는 supply_qty를 기준정보에서 정해 qty로 보낸다. 생산 시뮬레이터는 qty가 없을 때 supply_qty나 임의 수량으로 대체하지 않는다. 실제 메시지 수량만 사용한다. 공식 interface.md §3.7에 KIT 전용 필드를 옮기는 작업은 FMS 담당과 조율한다.

## 셀·스테이션 매핑

| 하역 station | node | zone |
|---|---|---|
| ST-S1-S | D_S1S | S1 |
| ST-S2-S | D_S2S | S2 |
| ST-S3-S | D_S3S | S3 |
| ST-S4-S | D_S4S | S4 |

station_type=키트 하역, agv_kind=부품을 검증한 뒤 station.zone_id를 사용한다. ST-KT/D_KT(키트 적재)는 출발지다. 차체 도킹 ST-S2-N, 창고 ST-WH, 알 수 없는 station은 하역 대상으로 거절한다. S4는 세 종류의 키트를 사용하므로 kit_code를 셀에서 추정하지 않는다.

## 상태 변경·사건

1. KIT_SUPPLY COMPLETED를 검사한다. ASSIGNED/TO_DROPOFF/FAILED/CANCELLED 등에서는 보충하지 않는다.
2. station/kit/qty를 모두 검증한 뒤 Factory.supply_kit(zone, kit_code, qty)를 호출한다.
3. 재고 증가와 KIT_SUPPLIED(equip_id, kit_code, qty, stock) 사건 하나를 생성한 뒤에만 seen_task_status에 (task_id, COMPLETED)를 저장한다.
4. 같은 task_id/status는 새 msg_id/revision으로 다시 와도 보충하지 않는다. 실패한 입력은 ignored와 로그에 이유를 남기며 키를 선점하지 않으므로 같은 task_id로 고쳐 재전송할 수 있다.

예: S2 재고 3에 qty=5 → stock=8, S2-EQ1의 KIT_SUPPLIED 한 건. OPC UA 기본 모드에서는 Cells.S2.Kits.KIT-S2.Stock과 Events.Buffer에 반영되고 DAS가 기존 equip/S2-EQ1/event 토픽으로 보낸다. 생산이 MQTT 사건을 직접 발행하지 않는다. BODY_TRANSFER 처리는 기존대로 유지한다.

완료한 배송량은 max_stock으로 자르거나 초과라는 이유로 버리지 않는다. 기존 --supply도 같은 정책이다. 예: 재고 6 + qty 5 → 11이며 이 사실을 그대로 사건으로 알린다. 공급량·발주 상한 정책은 FMS가 결정한다. 단, OPC UA Stock의 Int32 표현 범위를 넘는 합계는 변경 전에 거절한다.

결품 대기(--enforce-stock)는 다음 tick의 기존 WAIT_KIT 재개 조건을 따른다. 멱등 이력은 프로세스 메모리이며 재시작 후 과거 완료 task 재전송에 대한 영속 중복 방지는 제공하지 않는다.

## 검증 범위

신규 시험은 먼저 실패하는 것을 확인했다. `python -B -m unittest discover -s simulators -q`: **166개 PASS, 29.740초**, 실패·건너뜀 0. 실제 로컬 MQTT 입력 → OPC UA KIT_SUPPLIED 출력과 중복 사건 1회만 반영, 기존 BODY_TRANSFER 연결 경로 포함. 신규 수신 회귀는 정상/중복/수정 재시도/범위/상한 초과/전체 셀·키트 조합을 검사한다.

PR #86 실제 Java FMS 프로세스와의 공동 시연, 실물 장비 시험은 아직 실행하지 않았다. 부품 AGV의 KIT 출력 지원은 AGV PR #89 후속 변경으로 분리한다.
