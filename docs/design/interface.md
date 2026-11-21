# OnTrack 인터페이스 계약 v0.1

- 날짜: 2026-11-16
- 상태: 초안 (팀 검토 필요)
- 변경: 11/16 T3-8 — 예시를 기준정보에 맞춤(사양 코드), BF·OUT 단계와 재작업 순서, VDA 5050 머리 필드와 중복 판단 (`docs/sdd/T3-8-walking-skeleton/decision.md` D-019~D-021)
- 변경: 11/16 T3-8 4단계 — 설비·구역·AGV 목록은 기준정보 전부, 못 받은 것은 상태 `null`. 응답 모양은 `docs/api/tracking.md`
- 변경: 11/16 T3-19 M9 1차 — `/api/recommendations`에 기본 경보(설비 고장·통신 끊김·라인 막힘·인버터 트립)도 함께 나온다(`type`으로 구분), 확인 중복은 409. 응답 모양은 `docs/api/alerts.md`. 같은 날 `margin_state` 추가(§4 "무한대 두 가지"), AGV 작업 중 판단을 `nodeStates`로(§3.9)
- 변경: 11/17 T3-58 — 기준정보 배치를 Confluence 레이아웃에 맞춤: 부품 통로는 셀 남쪽 한 줄(y=39.4), 북쪽·서쪽 부품 통로(`N_W1`·`N_W2`) 삭제, 키팅 출구 교차로 INT-01 = `N_KT_W`~`N_KT`~`N_KT_E`·`D_KT`. 전체 y −15 (메인 라인 M1 y=1.4)
- 변경: 11/18 FMS–AGV `orderUpdateId` 규칙 추가(§3.9): 신규·재전송·취소 후 재개·재배정(통신 끊긴 AGV 예외 포함)·state 구분. 시뮬레이터(`simulators/agv`) 실제 동작 기준
- 변경: 11/18 T3-42·T3-27 변경안(제안, 팀 합의 전): `fms/task` `block_cause` 값 표(§3.7), 점유 대기와 order 갱신 규칙(§3.9 6), 수동 재배정 명령 토픽(§3.10, 동결(11/20) 뒤 후속). 통신 단절 후 재배정의 정본은 §3.9 4-1(서지우 결정 11/18)
- 변경: 11/19 T3-77 — `fms/assignment` `reason`에 `REASSIGN_AGV_STALLED`(진행 없음 재배정) 추가(§3.8), 통신은 살아 있는데 빈 채로 멈춘 차체 AGV의 재배정 규칙(§3.9 4-2). DB CHECK는 변경안(`docs/plan/T3-77-migration-proposal.sql`, V10 가정)을 사람이 반영한 뒤 저장된다
- 관련: `docs/adr/0008-realtime-websocket.md`, `docs/adr/0018-messaging-protocol.md`, `docs/adr/0019-vda5050.md`, `docs/adr/0020-data-flow-fanout.md`
- 기준정보: 팀 기준정보 시트(구역, 스테이션, 노드, 간선, 구간 거리표, AGV, 사양, 라우팅, 재고 기준, 공통 코드, 운영 기준, 투입 계획)

모든 프로그램은 이 문서의 토픽 이름과 JSON 필드를 그대로 쓴다. 바꾸려면 이 문서를 먼저 고치는 PR을 올린다.

## 1. 공통 규칙

| 항목 | 규칙 | 예 |
| --- | --- | --- |
| 필드 이름 | snake_case | `body_no`, `station_id` |
| 코드 값 | 대문자 + 밑줄 | `RUN`, `BODY_REGISTERED` |
| 시간 | ISO 8601, 시간대 포함. 보낼 때 `+09:00` | `2026-11-16T10:15:30.120+09:00` |
| DB 저장 | `timestamptz` (AGENTS.md §6) | |
| 식별자 | 기준정보 시트의 ID를 그대로 쓴다 | `S1-PLC1`, `ST-S1-S`, `AGV-B01` |
| 차체 번호 | `PV5-YYMMDD-####` | `PV5-261116-0001` |
| 메시지 ID | 모든 MQTT 메시지에 `msg_id`(UUID) | 같은 `msg_id`가 두 번 오면 두 번째는 무시 |
| 버전 | 토픽에 `v1`. 필드를 빼거나 뜻을 바꾸면 `v2` | 필드 추가는 v1 유지 |
| 단위 | 거리 m, 속도 m/s, 시간 s, 전류 A, 주파수 Hz | |

**MQTT 공통**

- 브로커: Mosquitto, 포트 1883. 인증 없이 시작하고, 시간이 남으면 사용자/비밀번호를 붙인다.
- QoS 1을 쓴다. 같은 메시지가 두 번 올 수 있으므로 받는 쪽은 `msg_id`로 중복을 막는다.
  - OnTrack은 현재값 토픽(`equip/+/status`, `equip/+/data`, `line/+/status`, `uagv/.../state`)을 **QoS 0으로 구독**한다(T3-106, 설정 `ontrack.mqtt.snapshot-qos`, 기본 0). 바뀔 때 + 1초마다 다시 오므로 서버가 꺼진 동안 브로커가 쌓을 필요가 없고, 쌓으면 영속 세션 대기열을 채워 사건까지 버려진다(T3-73 2차 측정 11/21). 사건 토픽(`.../event`, `vehicle/event`, `fms/task`, `fms/assignment`)은 QoS 1로 구독한다. 발행 쪽은 그대로 QoS 1이다(전달 QoS는 발행·구독 중 낮은 쪽).
- 상태 토픽(`.../status`, `uagv/.../connection`, `plan/released`)은 retained로 보낸다. 새로 붙은 구독자가 마지막 상태를 바로 받는다.
- 이벤트 토픽(`.../event`)은 retained를 쓰지 않는다.
- client_id는 `프로그램-노트북번호` 형식이다 (예: `das-equip-2`, `agv-sim-3`).

**시간 배속 (11/16 보류: 1배)**

- 지금은 실제 시간(1배)으로 돌린다. 값은 기준정보 운영 기준 시트의 `시간 배속` 하나만 쓴다. 프로그램에 숫자를 적지 않는다.
- 나중에 배속을 쓰면 공정·AGV 이동·배터리 시간만 나누고, 통신 끊김 판정·수집 주기·화면 갱신은 나누지 않는다. 배속을 바꾸면 모든 프로그램을 다시 시작한다.
- 메시지의 `ts`와 FMS의 `eta_s`·`pickup_eta_s`는 항상 실제 시각·실제 초다.

## 2. MQTT 토픽

발행자는 토픽마다 하나뿐이다. 설비 쓰기(명령)는 MQTT로 보내지 않는다. 설비에 쓰는 일은 작업자 HMI(현장 미니 PC의 설비 조작 화면)가 기본으로 한다. 작업자 HMI로 안 되면 미니 PC의 Node-RED가 Modbus TCP로 검사 인버터(`Q-CV1`)의 운전·정지만 쓴다. 처음 쓰기 전에 강사님께 안전 확인을 받는다(기준정보 태그 시트 3행).

| 토픽 | 발행 | 구독 | retained | 주기 |
| --- | --- | --- | --- | --- |
| `ontrack/v1/equip/{equip_id}/status` | 설비 DAS | OnTrack, FMS | 예 | 바뀔 때 + 1초 |
| `ontrack/v1/equip/{equip_id}/data` | 설비 DAS | OnTrack | 아니오 | 1초 |
| `ontrack/v1/equip/{equip_id}/event` | 설비 DAS | OnTrack, FMS | 아니오 | 생길 때 |
| `ontrack/v1/line/{zone_id}/status` | 설비 DAS | OnTrack, FMS | 예 | 바뀔 때 + 1초 |
| `ontrack/v1/vehicle/event` | 설비 DAS | OnTrack, FMS | 아니오 | 생길 때 |
| `ontrack/v1/plan/released` | OnTrack | FMS, 생산 시뮬레이터 | 예 | 계획 발행 때 |
| `ontrack/v1/fms/task` | FMS | OnTrack, 생산 시뮬레이터 | 아니오 | task 상태가 바뀔 때 |
| `ontrack/v1/fms/assignment` | FMS | OnTrack | 아니오 | 배정·재배정 때 |
| `ontrack/v1/fms/reassign-request` | OnTrack | FMS | 아니오 | 관제 요원이 수동 재배정할 때 (3.10, 동결(11/20) 뒤 후속, 제안) |
| `ontrack/v1/fms/reassign-result` | FMS | OnTrack | 아니오 | 위 요청을 처리한 뒤 (3.10, 동결(11/20) 뒤 후속, 제안) |
| `uagv/v2/ontrack/{agv_id}/order`, `/instantActions` | FMS | AGV 시뮬레이터 | 아니오 | 보낼 때 |
| `uagv/v2/ontrack/{agv_id}/state`, `/connection` | AGV 시뮬레이터 | FMS, OnTrack | state 아니오, connection 예 | state 1초 + 바뀔 때 |

- `equip_id`: 기준정보 설비 시트의 ID (`S1-PLC1`, `S2-EQ1`, `S4-EQ2`, `Q-CV1`(검사 라인 인버터), `BF-EQ1` 등).
- `zone_id`: 메인 라인과 버퍼 구역 (`IN`, `M1`~`M5`, `BF`). 메인 라인은 합의대로 가볍게 둔다: 라인 상태(가동·정지·막힘)와 STEP 이벤트만 보낸다.
- `agv_id`: 기준정보 AGV 시트의 ID. 기본은 `AGV-B01`~`AGV-B04`(차체 4대), `AGV-P01`, `AGV-P02`(부품 2대)이고, 시트에 행을 더하면 코드 수정 없이 늘어난다. VDA 5050의 manufacturer는 `ontrack`, serialNumber는 `agv_id`.
- 생산 시뮬레이터는 MQTT를 발행하지 않는다. OPC UA 노드에 값을 쓰고, 설비 DAS가 읽어 위 토픽으로 바꾼다. 실물 PLC·인버터와 같은 길이다. 설비 DAS가 붙기 전의 통합 시험에서는 예외로 생산 시뮬레이터가 `vehicle/event`, `equip/*/status`·`event`, `line/*/status`를 MQTT로 직접 발행할 수 있다(`--output mqtt`, 기본). DAS를 붙이면 `--output opcua`로 바꿔 같은 토픽을 두 곳에서 보내지 않는다. 생산 시뮬레이터는 `fms/task`를 구독해 `TO_DROPOFF`(AGV가 실음)이면 BF·셀에서 차를 빼고, `COMPLETED`(AGV가 내림)이면 목적지 공정(셀, CHASSIS는 Q1)에 넣는다.
- 통신 끊김: OnTrack은 `status`나 AGV `state`가 5초 동안 안 오면 `COMM_LOST`로 본다 (기준정보 운영 기준).

## 3. 메시지 형식

아래 예시가 기준이다. 모든 메시지에 `msg_id`와 `ts`가 들어간다. 단, VDA 5050 메시지(3.9)는 표준대로 `msg_id`·`ts` 대신 `headerId`·`timestamp`(UTC)를 쓴다. 필드를 더하는 것은 자유지만, 있는 필드를 빼거나 이름을 바꾸지 않는다.

같은 예시를 파일로 둔 것이 `docs/design/fixtures/`다. 예시를 고치면 fixture도 같은 PR에서 고친다.

### 3.1 설비 상태 `equip/{equip_id}/status`

`state`는 `RUN`(가동), `IDLE`(대기), `STOP`(정지), `FAULT`(고장) 중 하나. 고장이면 `alarm_code`가 채워진다.

```json
{"msg_id":"7f1c...","ts":"2026-11-16T10:15:30.120+09:00","equip_id":"S1-PLC1","state":"RUN","current_body_no":"PV5-261116-0003","alarm_code":null,"source":"OPC_UA"}
```

### 3.2 설비 값 `equip/{equip_id}/data`

설비마다 값이 다르므로 `values` 안에 태그 시트의 항목 이름으로 넣는다.

```json
{"msg_id":"...","ts":"...","equip_id":"Q-CV1","values":{"set_hz":40.0,"output_hz":40.0,"output_a":1.8,"run_cmd":5057,"run":true}}
{"msg_id":"...","ts":"...","equip_id":"S1-PLC1","values":{"d200":12345,"count":0}}
```

키는 영어 snake_case이고 설비마다 다르다(설비 DAS 매핑 `docs/design/das-mapping.md` §8). OnTrack은 키를 검사하지 않고 그대로 저장·전달한다.
`values`는 비어 있지 않은 객체이고, 값은 숫자·참거짓·글자·`null` 중 하나다. `null`은 "값 모름"(그 태그를 못 읽음)이다. 객체·배열은 거부한다. OnTrack은 data를 DB에 저장하지 않고 설비별 마지막 `values`만 들고 있다가 설비 상세에 싣는다(T3-47).

### 3.3 설비 이벤트 `equip/{equip_id}/event`

`event_type`은 `JUDGMENT`(판정), `FAULT`, `RECOVER`, `KIT_CONSUMED`(키트 사용), `KIT_SUPPLIED`(키트 보충) 중 하나. 판정이 NG이면 `ng_code`는 공통 코드 NG01~NG07 중 하나.

| `event_type` | 추가 필드 |
| --- | --- |
| `JUDGMENT` | `body_no`, `result`(`OK`/`NG`), `ng_code`(OK면 `null`) |
| `FAULT` | `alarm_code`(같은 설비 `status`의 `alarm_code`와 같은 값) |
| `RECOVER` | `alarm_code`는 `null` |
| `KIT_CONSUMED` | `body_no`, `kit_code`(기준정보 키트 시트), `stock` |
| `KIT_SUPPLIED` | `kit_code`, `qty`(이번에 보충한 수량), `stock` |

```json
{"msg_id":"...","ts":"...","equip_id":"S2-EQ2","event_type":"JUDGMENT","body_no":"PV5-261116-0003","result":"NG","ng_code":"NG03"}
{"msg_id":"...","ts":"...","equip_id":"S2-EQ1","event_type":"FAULT","alarm_code":"EQ_FAULT"}
{"msg_id":"...","ts":"...","equip_id":"S2-EQ1","event_type":"RECOVER","alarm_code":null}
{"msg_id":"...","ts":"...","equip_id":"S2-EQ1","event_type":"KIT_CONSUMED","body_no":"PV5-261116-0003","kit_code":"KIT-S2","stock":5}
{"msg_id":"...","ts":"...","equip_id":"S2-EQ1","event_type":"KIT_SUPPLIED","kit_code":"KIT-S2","qty":3,"stock":8}
```

모든 설비 이벤트에 `msg_id`와 `ts`가 있다(중복 제거와 시간순 정렬에 쓴다). `stock`은 **그 셀에서 그 키트의 남은 수량(정수, 필수)**이다. 결품을 허용하면 **음수**도 보낸다(D-074). OnTrack은 `stock`을 그대로 현재 수량으로 쓰고 다시 계산하지 않는다. `KIT_CONSUMED`는 사용한 뒤, `KIT_SUPPLIED`는 보충한 뒤의 값이다. 구역은 `equip_id`로 기준정보 설비 시트에서 찾고, 같은 구역에 키트가 여러 종류면(예: S4) 키트마다 따로 센다. 재주문점은 기준정보 재고 기준 시트에서 가져온다. 보충 이벤트가 없으면 재고가 줄기만 하므로 `KIT_SUPPLIED`를 둔다. 재고 기준 시트에 없는 셀·키트 조합은 거부한다. 같은 셀·키트에서 더 오래된 `ts`는 현재 수량을 바꾸지 않고, 같은 `ts`면 먼저 저장된 이벤트가 남는다(T3-64, `docs/api/tracking.md` "셀 키트 재고").

### 3.4 라인 상태 `line/{zone_id}/status`

`state`는 `RUN`(가동), `STOP`(정지), `BLOCKED`(막힘) 중 하나. BF는 점유 칸 수도 보낸다. `STOP`은 그 구역의 설비가 고장일 때, `BLOCKED`는 다음 구역·버퍼가 가득 차 못 내보낼 때다. 원인은 `stop_reason`에 사람이 읽는 말로 적는다(예: `설비`, `물류(BF 만차)`).

```json
{"msg_id":"...","ts":"...","zone_id":"BF","state":"RUN","occupied":1,"capacity":2,"stop_reason":null}
```

### 3.5 차량 이벤트 `vehicle/event`

확정된 작업지시서의 두 이벤트를 그대로 쓴다. `BODY_REGISTERED`는 IN에서 한 번, `STEP`은 공정마다 `ARRIVE`→`START`→`END` 순서로 온다.

- `spec`은 기준정보 사양 시트의 `spec_code`(`CARGO`, `PASSENGER`, `WAV`, `CHASSIS`).
- `step_id`는 기준정보 라우팅 시트의 `zone_id`(`M1`~`M5`, `BF`, `S1`~`S4`, `Q1`~`Q3`, `OUT`). `CHASSIS`는 셀 단계가 없다.
- 라우팅 시트에서 시작 시각이 없는 공정(`BF`, `OUT`)은 `ARRIVE`→`END`만 온다.
- `result`는 판정이 있는 공정(셀, Q1~Q3)의 `END`에만 `OK`/`NG`를 넣고, 나머지는 `null`이다.
- NG 뒤 재작업은 같은 공정에서 `START`→`END`를 다시 보낸다(`ARRIVE` 없음). 받는 쪽은 이것을 2회차로 센다.

```json
{"msg_id":"...","ts":"...","event_type":"BODY_REGISTERED","body_no":"PV5-261116-0003","spec":"CARGO","plan_id":"PLAN-261116-01","plan_seq":3}
{"msg_id":"...","ts":"...","event_type":"STEP","body_no":"PV5-261116-0003","step_id":"S2","phase":"END","result":"OK","ng_code":null}
```

### 3.6 투입 계획 `plan/released`

MES는 이번 범위 밖이다. 권한이 있는 사용자가 Vue에서 투입 계획 파일을 올리면 OnTrack이 검증한 뒤 이 토픽으로 보낸다. 같은 `plan_id`가 다시 오면 받는 쪽은 새로 만들지 않고 덮어쓴다.

```json
{"msg_id":"...","ts":"...","plan_id":"PLAN-261116-01","version":1,"items":[{"seq":1,"spec":"CARGO","qty":3,"planned_start":"2026-11-16T13:00:00+09:00","priority":0},{"seq":2,"spec":"PASSENGER","qty":1,"planned_start":null,"priority":0}]}
```

### 3.7 FMS task `fms/task`

`type`은 `BODY_TRANSFER`(차체 운반), `KIT_SUPPLY`(키트 공급), `CHARGE`(충전). `status`는 기준정보 공통 코드의 운송 작업 상태를 쓴다: `PLANNED`(예정) → `ASSIGNED` → `TO_PICKUP` → `LOADING` → `TO_DROPOFF` → `UNLOADING` → `COMPLETED`. 막히면 `BLOCKED`, 실패하면 `FAILED`, 취소하면 `CANCELLED`.

```json
{"msg_id":"...","ts":"...","task_id":"T-000123","type":"BODY_TRANSFER","status":"ASSIGNED","body_no":"PV5-261116-0003","plan_id":"PLAN-261116-01","plan_seq":3,"spec":"CARGO","leg":1,"from_station":"ST-BF-OUT","to_station":"ST-S2-N","agv_id":"AGV-B01","eta_s":48,"pickup_eta_s":20,"block_cause":null,"revision":2}
```

- **`KIT_SUPPLY`(키트 공급, T3-45).** 셀의 키트 재고가 `inventory_policy`의 `reorder_point` 이하가 되면 FMS가 만든다. 정본은 이 절이다(생산 시뮬레이터 쪽 수신 규칙은 `docs/design/kit-supply.md`).
  - 추가 필드 두 개. `kit_code`(키트 코드, 예 `KIT-S2`)와 `qty`(공급 수량, 정수)는 **`KIT_SUPPLY`일 때만** 들어 있다. `BODY_TRANSFER`에는 필드 자체가 없다(`null`이 아니라 없음). `qty`는 기준정보 `inventory_policy`의 `supply_qty`이고, FMS는 `max_stock`으로 자르지 않는다.
  - `plan_id`, `plan_seq`, `unit`, `leg`, `body_no`(와 `vehicle_no`)는 `null`이다. 백엔드가 `plan_seq`·`leg`의 0을 거부하므로 0이 아니라 `null`로 보낸다.
  - `task_id`는 `SUP-{구역}-{kit_code}-{재고 부족을 일으킨 이벤트 시각(epoch 밀리초)}`이다. 예: `SUP-S2-KIT-S2-1794994200000`. 같은 이벤트가 다시 처리돼도 같은 id다.
  - `from_station`은 `ST-KT`(키팅대), `to_station`은 `ST-{구역}-S`(`ST-S1-S`~`ST-S4-S`, 키트 하역)이다. 배정되는 AGV는 부품 AGV(`AGV-P01`·`AGV-P02`)뿐이다.
  - 생산 시뮬레이터는 `status`가 `COMPLETED`인 `KIT_SUPPLY`를 받으면 `to_station`의 구역에 `kit_code`를 `qty`만큼 채우고 `KIT_SUPPLIED` 이벤트를 낸다. 같은 `task_id`의 `COMPLETED`는 한 번만 반영한다.
  - `[확인 필요]` `spec`은 코드상 값이 없어 `null`로 나가지만 테스트가 단정하지 않는다. FMS 재시작 뒤 같은 재고 부족 이벤트가 다시 오면 같은 `task_id`로 `COMPLETED`가 한 번 더 나갈 수 있다(시뮬레이터의 `task_id` 기준 중복 제거에 기댄다).
- `plan_seq`, `spec`, `leg`(1 = BF → 셀, 2 = 셀 → 검사), `block_cause`, `revision`은 T3-26에서 더한 필드다(FMS가 이미 보내는 값, 필드 추가라 v1 유지).
- **`revision`은 필수다.** FMS는 task의 상태나 내용(예: `eta_s`, `pickup_eta_s`)이 바뀌면 revision을 올린다. 발행 사이에 여러 번 바뀌면 수신한 번호가 건너뛸 수 있다("1씩"으로 가정하지 말고 크기만 비교한다). OnTrack은 양의 64비트 정수로 받고, 같은 `task_id`에서 마지막으로 반영한 값보다 큰 경우에만 반영한다(늦게 온 옛 상태로 되돌아가지 않게). 필드가 없으면 거부한다. #55 기준 첫 `PLANNED` 발행의 revision은 2다. #60이 반영되면 FMS의 시작 시각(밀리초)을 기준으로 시작하므로 첫 발행은 시작 시각 + 1이 된다(T3-27).
- OnTrack은 task가 어느 상태로 처음 와도 새 task로 만든다. `PLANNED`가 먼저 온다고 가정하지 않는다(T3-26 decision D-066).
- 첫 상태의 정본은 `PLANNED`(예정, 11/15 결정)다. FMS는 `REQUESTED`를 보내지 않는다. 공통 코드 시트에 `REQUESTED`(요청됨)도 남아 있어서 OnTrack은 옛 값으로 받아 주지만, 새로 쓰지 않는다(시트 정리는 기준정보 담당과 확인 필요).
- **`eta_s`(정수 초)는 task 전체가 끝날 때(최종 배송 완료)까지 남은 시간이다.** BF 슬롯이 비는 시간이 아니다. 실제 동작(2026-11-20 main `FmsMqttHandler.currentEta`·`publishChanges`를 읽어 확인):
  - 경로 거리 ÷ 속도로 계산한다. 적재·하역 시간은 들어 있지 않다.
  - **계산할 수 없는 상태(`BLOCKED` 등)에서는 `null`이 아니라 마지막으로 낸 값을 그대로 다시 낸다.**
  - 종료(`COMPLETED`·`FAILED`·`CANCELLED`)면 `0`이다. 배정된 적이 없어 계산한 적이 없으면 `null`이다.
  - OnTrack 정지 권고는 `eta_s`를 쓰지 않는다. BF 쪽은 아래 `pickup_eta_s`를 쓴다.
- **`pickup_eta_s`(정수 초, T3-86·T3-87, 11/20 합의).** BF 픽업 task가 `TO_DROPOFF`로 바뀌기(차체를 싣고 BF 슬롯이 비기)까지 남은 시간이다. 필드 추가라 v1 유지. 정본은 이 절이다.
  - **값:** `ASSIGNED`·`TO_PICKUP` = 픽업 지점까지 남은 거리 ÷ 무적재 속도(올림) + 적재 5초. `LOADING` = 5초 − 적재 경과(하한 0). 적재 5초는 임시값이다(기준정보 상·하차 30초와 다르다. AGV 시뮬레이터 `--dwell-sec` 기본 5초에 맞춘 것). 그래서 `TO_PICKUP`에서 `LOADING`으로 넘어갈 때 값이 늘지 않는다.
  - **`null`:** 위 세 상태가 아닐 때(`PLANNED`, `BLOCKED`, `TO_DROPOFF` 이후, 종료), 담당 AGV가 통신 끊김(`LOST`)이거나 일시정지(`paused`)일 때. `eta_s`와 달리 마지막 값을 유지하지 않는다. 이유 코드는 따로 없고 `status`·`block_cause`로 구분한다.
  - **0이어도 픽업 완료가 아니다.** BF 슬롯 해제는 `status`가 `TO_DROPOFF`로 바뀐 것으로만 판단한다.
  - 모든 `type`에 필드가 들어간다. `KIT_SUPPLY`도 정상 배정(`Dispatcher` → `FmsMqttHandler.afterChange`가 `RemainingTime`을 저장)을 거치면 `pickupEta`가 type을 보지 않아 픽업 단계에서 값을 계산하는 경로가 있다. `[확인 필요]` `KIT_SUPPLY`의 `pickup_eta_s`가 실제 MQTT로 나가는지는 검증하지 않았다(`PickupEtaTest`에 `KIT_SUPPLY` 경우가 없다).
  - **OnTrack이 쓰는 task(후보 조건):** `type = BODY_TRANSFER` + `from_station`이 BF 출구(`ST-BF-OUT`) + 담당 `agv_id`가 있음 + `status`가 `ASSIGNED`·`TO_PICKUP`·`LOADING` 중 하나. 이 조건이 아니면 `pickup_eta_s`를 보지 않는다(`TO_DROPOFF`부터는 슬롯 해제로 보고 대상에서 뺀다).
  - AGV 위치를 모르면(배정 직후, 셀 고장 이동처럼 마지막 노드가 경로에 없을 때) 배정 시점 값(경로 처음부터 픽업까지 + 5초)을 낸다. `[확인 필요]` 마지막 노드가 경로 밖이면 실제보다 작을 수 있다(승재님 판단 대기).
  - **`ts`와 다시 보내는 때:** `ts`는 발행 시각이고, 발행할 때마다 `pickup_eta_s`를 그 시각 기준으로 다시 계산한다(옛 값을 다시 싣지 않는다). FMS는 주기적으로 다시 보내지 않는다. 상태가 바뀔 때, 그리고 AGV state를 받아 `eta_s` 또는 `pickup_eta_s`가 마지막 발행보다 5초 이상 바뀌었을 때만 `revision`을 올려 보낸다. 그래서 AGV가 멈춰 있으면 `ts`가 오래된 채로 남는다. 재배정하면 `fms/assignment` 뒤에 새 `agv_id`·새 값으로 `revision`을 올려 보낸다.
  - **OnTrack이 받는 규칙:** 받은 값을 그대로 쓰고 `ts` 이후 지난 시간을 빼지 않는다. 정지한 AGV를 구분할 수 없어 시간을 빼면 멈춘 AGV의 값이 0초까지 줄어들기 때문이다. **그대로 쓴다고 안전한 것은 아니다.** AGV가 멈추거나 늦어지면 실제 남은 시간은 늘어나는데 받은 값은 그대로라 **낙관적인(실제보다 작은) 값**이 된다. 필드가 없으면 `null`(모름), 음수면 메시지를 거부한다.
  - **무효 판정은 별도 방어 조건이다:** `ts`가 30초보다 오래됨, `null`, 담당 AGV 통신 끊김·상태 모름, 진행 없음(`AGV_STALLED`, 기본 20초)이면 "확인 필요"로 보고 쓰지 않는다. 이 조건들은 오래 멈춘 값을 걸러 낼 뿐이고, **감지되기 전(최대 30초, 진행 없음은 20초)의 오차까지 막아 주지 않는다.** 그동안은 위의 낙관적인 값이 쓰인다. 30초는 임시값(`BfPickupEtaSource.DEFAULT_STALE_AFTER`)이다. FMS가 paused 전환을 바로 `null`로 보내면(아래 후속 수정 ①) 이 구간이 줄어든다.
  - `[확인 필요]` FMS 후속 수정 필요(#121 리뷰, 11/20): ① 상태 변화 없이 `paused`만 되거나 풀리면 숫자 ↔ `null` 전환이 바로 발행되지 않는다(위 5초 조건이 두 값이 모두 숫자일 때만 본다). 그동안 OnTrack은 마지막 숫자를 쓰다가 진행 없음(20초)이나 30초 기준에 걸린다. ② `LOADING` 경과를 실제 시계로 재서 일시정지 시간도 적재가 진행된 것으로 센다. ③ `BLOCKED`에서 `LOADING`으로 돌아오면 적재 경과가 처음(5초)부터 다시 시작한다.
- FMS가 보내는 `fms/task`에는 위 표의 필드 외에 `unit`, `ready`, `vehicle_no`, `source`, `destination`, `priority`, `planned_start`도 들어 있다. 필드 추가라 v1은 유지하고, OnTrack은 읽지 않는다(`[확인 필요]` 표에 정식으로 올릴지).
- **`block_cause` 값 (T3-42 제안).** `status`가 `BLOCKED`일 때만 채운다(아니면 `null`). OnTrack은 값을 해석하지 않고 그대로 보여 준다. 값은 대문자 + 밑줄이다.

  | 값 | 뜻 | 상태 |
  | --- | --- | --- |
  | `AGV_LOST` | 맡은 AGV 통신 끊김(§3.9 4-1) | main에 있음 (`FmsMqttHandler`) |
  | `ORDER_CANCELLED` | order 취소가 끝났고 재배정 대기 | main에 있음 (`FmsMqttHandler`). PR #86 브랜치에도 있음 |
  | `ORDER_CANCELLED_LOADED` | 취소가 끝났지만 AGV가 적재 중이라 자동 재배정 안 함 | main에 있음 (`FmsMqttHandler`). PR #86 브랜치에도 있음 |
  | `UNKNOWN_NODE` | AGV 위치 노드를 몰라 경로를 못 구함 | main에 있음 (`Dispatcher`) `[확인 필요]` 아래 "내부 대기 사유" 참고 |
  | `INTERSECTION_OCCUPIED` | 교차로 점유 대기 | **제안** (기준정보 공통 코드 "AGV 대기 사유"에 이미 있음) |
  | `EDGE_OCCUPIED` | 구간(통로) 점유 대기 | **제안** (같은 시트에 있음) |
  | `ROUTE_BLOCKED` | 경로 차단 | **제안** (같은 시트에 있음) |
  | `LOAD_MISMATCH` | 픽업 중(`TO_PICKUP`·`LOADING`) AGV가 보고한 `loads`가 비어 있지 않은데 기대 적재물(차체 `body_no`, 없으면 `task_id`)이 없음. 다른 차체·적재물을 실은 것(잘못된 셀 픽업 등)으로 보고 보정·재배정하지 않는다 | main에 있음 (`TaskBoard.onAgvProgress`, T3-95) |
  | `DEADLOCK_SUSPECTED` | 교착 의심: AGV끼리 서로 기다리는 순환을 찾음. 자동 해소·재배정·우회는 하지 않는다 | **제안** (T3-42 PR #112 브랜치에만 있음, main 미병합. #112 병합 때 확정) |

  - 구현 상태의 근거: 2026-11-18 `origin/main`(e5f4e6a)의 `fms/src/main/java/com/sfaas3/team3/fms/mqtt/FmsMqttHandler.java`(`AGV_LOST` 48행, `ORDER_CANCELLED[_LOADED]` 75~76행·371행)와 `origin/feat/fms-kit-supply`(PR #86 브랜치, 83~84행·437행)를 읽어 확인했다. 실제로 MQTT로 나가는지(실행)는 확인하지 못했다.
  - **`Dispatcher`의 내부 대기 사유는 `block_cause`가 아니다.** `NO_IDLE_AGV`, `NO_ROUTE`, `UNKNOWN_NODE`, `NO_CELL`, `UNKNOWN_SPEC`, `NO_SOURCE`, `INTERNAL_ERROR`는 `Dispatcher.Waiting.reason`(배정 라운드에서 아직 배정하지 못한 task의 사유)이고, 이 값을 `fms/task`로 내보내는 코드는 main에서 찾지 못했다(`Round.waiting()`을 읽는 곳 없음). 배정 전 task는 `PLANNED` 그대로이고 `BLOCKED`가 아니다. `block_cause`는 `TaskBoard.block(agvId, cause)`가 `BLOCKED`로 바꿀 때(그 호출은 `AGV_LOST`, `ORDER_CANCELLED[_LOADED]`뿐)와 `TaskBoard.onAgvProgress`가 적재물 불일치로 `LOAD_MISMATCH`를 넣을 때 채운다. `UNKNOWN_NODE`는 이름이 같지만 `block_cause`로 나가는 경로는 확인하지 못했다(`[확인 필요]`: 이 값을 표에서 뺄지).
  - 점유 대기도 `BLOCKED`로 알린다. 대기가 풀리면 FMS는 task를 막히기 전 단계로 되돌리고 `block_cause`를 `null`로 보내며 `revision`을 올린다.
  - `[확인 필요]` 점유 대기마다 `fms/task`가 한 번씩 더 나가면 짧은 대기에도 `revision`이 계속 오른다. 일정 시간(예: 3초) 이상 기다린 때만 `BLOCKED`로 알릴지 정해야 한다. 이 값은 지어내지 않고 FMS·기준정보 담당과 정한다.
  - `[확인 필요]` 교착(서로 기다림) 사유 값. 기준정보 "AGV 대기 사유"에는 없다. T3-42 교착 규칙이 정해지면 값을 정한다. 지금 제안 값은 위 표의 `DEADLOCK_SUSPECTED`(PR #112)이고, 이 문장은 #112 병합 때 정리한다(T3-95).
  - `LOAD_MISMATCH`·`DEADLOCK_SUSPECTED`의 근거: 2026-11-20 `origin/main`(77dc1e0)의 `fms/.../task/domain/TaskBoard.java`(`onAgvProgress`, `setBlockCause("LOAD_MISMATCH")` 516행)와 `origin/feat/T3-42-fms-traffic`(PR #112, c7c2aba)의 `FmsMqttHandler.trafficCause`(`DEADLOCK_SUSPECTED`)를 읽어 확인했다. 실제로 MQTT로 나가는지(실행)는 확인하지 못했다. 이 두 원인을 경보(`TASK_BLOCKED` 제안)로 알리는 규칙은 T3-94에서 정한다(`docs/design/agv-fault-handling.md` §7.3-1, PR #124).
  - `[확인 필요]` 대기하는 노드·구간 이름(`INT-01` 등)을 따로 필드로 줄지, `detail`로 줄지. 지금 `fms/task`에는 둘 다 없다.
  - `[확인 필요]` `CHARGING`, `LOADING`, `UNLOADING`은 "AGV 대기 사유"에 있지만 막힌 것이 아니라 정상 단계라 `block_cause`에 쓰지 않는다.
- `fms/assignment`는 FMS가 `fms/task`보다 먼저 보낼 수 있다. OnTrack은 먼저 온 배정을 버리지 않는다.

### 3.8 배정 `fms/assignment`

배정과 재배정 이유를 화면에 보여 주기 위한 메시지. `reason`은 `NEAREST`, `REASSIGN_CELL_FAULT`, `REASSIGN_AGV_LOST`, `REASSIGN_AGV_STALLED`, `MANUAL` 중 하나. `REASSIGN_AGV_STALLED`는 통신은 살아 있는데 빈 채로 멈춘 AGV의 task를 넘긴 것이다(§3.9 4-2, T3-77). `prev_agv_id`는 멈췄던 AGV.

```json
{"msg_id":"...","ts":"...","task_id":"T-000123","agv_id":"AGV-B02","prev_agv_id":"AGV-B01","reason":"REASSIGN_AGV_LOST","detail":"AGV-B01 통신 끊김 5초"}
```

### 3.9 VDA 5050 `uagv/v2/...`

VDA 5050 2.x 표준 형식을 쓴다. 우리가 정한 것은 아래뿐이다.

- order의 `nodes[].nodeId`와 `edges[].edgeId`는 기준정보 노드·간선 시트의 ID. 경로는 FMS가 그래프로 계산한다. 부품 AGV는 키팅대에서 셀 남쪽 도킹(`ST-S1-S`~`ST-S4-S`)으로 가는 셀 남쪽 부품 통로(y=39.4 한 줄)를 쓴다. 메인 라인(M1~M5)과는 닿지 않는다(T3-58).
- order의 `orderId`는 `task_id`와 같게 둔다.
- state에서 OnTrack이 쓰는 필드: `agvPosition`(x, y, theta), `lastNodeId`, `driving`, `batteryState.batteryCharge`, `errors`, `loads`, `orderId`, `nodeStates`, `edgeStates`.
- **OnTrack은 `nodeStates`로 작업 중을 판단한다.** `nodeStates`·`edgeStates`가 남아 있거나, `driving`이 `true`이거나, `loads`가 있으면 작업 중이다. `orderId`로는 판단하지 않는다(VDA 5050은 주문을 끝내거나 취소해도 `orderId`를 남긴다). 그래서 AGV·FMS는 주문을 끝내면 `nodeStates`·`edgeStates`를 빈 배열로 보내야 한다. 두 필드는 VDA 5050 필수 필드이므로 빼지 않는다. 빠지면 OnTrack은 그 AGV를 "작업 여부 모름"으로 보고 쉬는 AGV로 세지 않는다(T3-8 decision D-064).
- **order 갱신 규칙 (`orderId`·`orderUpdateId`·`sequenceId`).** AGV 시뮬레이터가 구현한 범위만 계약으로 한다. 진행 중 갱신은 base는 바꾸지 않고 `horizon`만 바꾸는 방식(규칙 6)만 쓴다. 규칙 6의 시뮬레이터 쪽은 PR #89로 병합됐다(12e7850). FMS가 base/`horizon` 형식의 order를 보내는 구현은 T3-42에서 하며, 지금 FMS는 아직 보내지 않는다. `orderUpdateId`는 필수다. 없거나 0 이상 4294967295 이하의 정수가 아니면 AGV는 `orderUpdateError`로 거절한다. `[확인 필요]`는 코드로 확인되지 않았거나 팀 합의가 필요한 정책이다.
  1. **신규 작업.** AGV가 처음 받는 `orderId`는 `orderUpdateId`가 UInt32 아무 값이어도 수락한다. FMS는 `0`으로 보낸다. 첫 노드의 `sequenceId`는 `0`이고 노드는 짝수, 간선은 홀수로 이어진다. 첫 노드는 AGV의 현재 `lastNodeId`와 같아야 한다. 적재 중(`loads`가 있음)인 AGV는 다른 `orderId`를 받지 않고(`orderError`), 진행 중이거나 취소 대기 중인 AGV는 새 `orderId`를 받지 않는다(`orderUpdateError`). 같은 `orderId`의 더 높은 `orderUpdateId`로 `horizon`만 이어 붙이는 갱신은 규칙 6의 예외다.
  2. **동일 작업 재전송.** 같은 AGV에 같은 `orderId`와 같은 `orderUpdateId`가 다시 오면 중복이다. 에러 없이 무시하고 현재 state만 다시 보고한다(진행 중이어도 같다). 재전송마다 값을 올리지 않는다. 더 낮은 `orderUpdateId`는 `orderUpdateError`로 거절하고 현재 주문을 유지한다. 같은 `orderId`·`orderUpdateId`인데 `nodes`·`edges` 내용이 다르면 거절한다(`orderUpdateError`, 시뮬레이터 PR #89가 `nodes`·`edges` 내용을 비교한다, 병합됨 12e7850). FMS는 같은 값에 다른 내용을 보내지 않는다.
  3. **취소 후 같은 AGV에서 재개.** `cancelOrder`가 `FINISHED`로 확인된 뒤에만 보낸다(`actionStates`의 `actionId`로 확인). `orderId`는 같게 두고 `orderUpdateId`를 이전 수락 값보다 크게 올린다. 첫 노드는 AGV의 현재 노드이고, 첫 노드 `sequenceId`는 state의 `lastNodeSequenceId`와 같아야 한다. 이후 간선은 +1, 노드는 +2씩 이어가며 0으로 되돌리지 않는다. 적재물은 보존되어 다시 싣지 않는다. 취소 대기 중에 더 높은 `orderUpdateId`를 보내면 거절한다. 진행 중 갱신은 규칙 6의 `horizon` 갱신만 받고 그 밖에는 거절한다. 정상 완료 직후 같은 `orderId`를 같은 규칙으로 이어받는 것도 수락한다(`[확인 필요]` FMS가 이 경로를 쓰는지).
  4. **다른 AGV로 재배정.** 기존 AGV가 취소 `FINISHED`이고 `loads=[]`, `nodeStates=[]`, `edgeStates=[]`인 것을 확인한 뒤에만 재배정한다. 적재 중이면 자동 재배정하지 않는다. 새 AGV는 그 `orderId`를 처음 받는 것이므로 1번(신규 작업)을 따른다. `sequenceId`는 0부터이고 첫 노드는 새 AGV의 현재 노드이며, 기존 AGV의 마지막 `sequenceId`를 복사하지 않는다. `orderUpdateId`는 기존 시도보다 큰 값으로 한다(`[확인 필요]` 시뮬레이터는 값의 크기를 요구하지 않으므로 FMS 쪽 합의 사항). 새 AGV가 같은 `orderId`를 이전에 수행하고 다른 일로 넘어간 적이 있으면 시뮬레이터가 거절한다(`[확인 필요]` 이때 새 `orderId`를 쓰면 `task_id`와 같게 둔 규칙과 충돌하므로 정책이 필요하다).
  아래 4-1이 통신 단절 후 재배정의 **정본이다(서지우 결정, 2026-11-18 슬랙 DM)**. 수동 재배정 통로는 동결(11/20) 전에는 어렵고, 자동으로 넘기지 못하는 경우(적재 중 등)는 T3-61 경보로 사람이 현장에서 확인한다.
  4-1. **통신이 끊긴 AGV의 재배정(4번의 예외).** 끊긴 AGV(`connectionState`가 `CONNECTIONBROKEN` 또는 `OFFLINE`)는 `cancelOrder`를 받을 수 없고 `FINISHED`도 줄 수 없다. 그래서 4번의 "취소 `FINISHED` 확인"은 이 경우에 한해 아래 조건으로 대신한다. 이 규칙은 **끊긴 AGV는 멈춰 있다**는 가정 위에 있다(`[확인 필요]` 실물·시뮬레이터가 끊긴 동안 계속 주행하는지는 확인되지 않았다. 계속 주행하면 이 규칙을 쓰지 않는다).
     - **언제.** 끊김 판정(기준정보 운영 기준 `통신 끊김 판정 시간`, 5초) 뒤에 기준정보 운영 기준 `재배정 대기 시간`(10초, 11/18 서지우와 합의)이 더 지나야 재배정한다. 마지막 state 기준으로 합쳐 15초 뒤다. FMS는 이 항목을 읽고, 없으면 기본 10초를 쓴다. 그 전에는 task를 `BLOCKED`로 두고 기다린다. `[확인 필요]` 운영 기준 시트의 `재배정 대기 시간` 행은 서지우가 추가하기로 했다.
     - **그 전에 돌아오면.** 끊김 판정과 재배정 대기(합쳐 15초)가 지나기 전에 AGV 가 돌아오면 재배정하지 않고 그 task 를 그대로 재개한다.
     - **적재 여부.** 끊기기 전 마지막 state에서 `loads`가 비어 있고, 그 order의 픽업 노드가 `nodeStates`에 남아 있으며 `driving`이 `true`(아직 픽업 노드에 도착하기 전)일 때만 자동 재배정한다. 그 밖에는(`loads`가 있었거나, 픽업 노드에 도착했거나 정차 중이거나, 마지막 state를 모르면) 자동 재배정하지 않고 `BLOCKED`로 둔다(적재 중 취소는 자동 재배정하지 않는 4번 규칙과 같다). `[확인 필요]` 마지막 state와 끊김 사이에 AGV가 픽업 노드에 도착해 적재했을 수 있어 틈이 완전히 닫히지는 않는다. 같은 차체를 두 AGV가 맡지 않게 하는 추가 조건(예: 마지막 state 시각과 끊김 시각의 간격 제한)은 합의가 필요하다.
     - **같은 order 확인.** 재배정 조건에는 마지막 state 의 `orderId`가 그 task 와 같다는 확인도 들어간다(같은 차체를 두 AGV 가 맡지 않게 하는 안전장치이며, 위 `loads` 없음·픽업 노드 남음·`driving=true` 조건에 더해진다).
     - **`[확인 필요]` 아직 정하지 않은 것.** `BLOCKED`일 때 `fms/task`의 `block_cause`에 넣을 값, 돌아온 AGV의 `cancelOrder`가 계속 `FINISHED`가 되지 않을 때의 규칙.
     - **재배정.** 새 AGV는 4번과 똑같이 한다(`sequenceId` 0부터, `orderUpdateId`는 기존 시도보다 큰 값). 끊긴 AGV의 취소 확인을 기다리지 않는다.
     - **그 task의 진행 판단.** 재배정 뒤에는 새 AGV의 위치·state로만 판단한다. 끊겼던 AGV의 state는 `serialNumber`가 달라 그 시도의 결과로 보지 않는다(5번).
     - **끊겼던 AGV가 돌아왔을 때.** FMS는 다른 order를 주기 전에 바로 `cancelOrder`를 보낸다(`actionId`로 `FINISHED` 확인). 그때까지 그 AGV에 새 order를 보내지 않고 배차 후보에서 뺀다. 돌아온 AGV의 `orderId`는 이미 다른 AGV로 넘어간 task의 것이므로, 그 `orderId`로 task 상태를 바꾸지 않는다. 취소가 `FINISHED`이고 `nodeStates`·`edgeStates`가 비고 `loads`가 없으면 다시 쉬는 AGV로 본다. `loads`가 남아 있으면 쉬는 AGV로 세지 않는다(사람이 확인한다).
     - **돌아온 AGV 의 취소가 늦을 때.** 돌아온 AGV 에 보낸 `cancelOrder`가 10초 안에 `FINISHED`가 되지 않아도 그 task 를 실패 처리하지 않고 AGV 를 후보에서 뺀 채로 둔다. 같은 `actionId`의 `FINISHED`가 늦게 와도 받아서, `FINISHED` + 빈 `nodeStates`·`edgeStates` + `loads` 없음이면 다시 쉬는 AGV 로 돌린다. 다른 `actionId`의 `FINISHED`는 무시한다. `[확인 필요]` 끝내 `FINISHED`가 오지 않는 경우의 규칙(재전송·알림)은 아직 정하지 않았다.
  4-2. **통신은 살아 있는데 빈 채로 멈춘 AGV의 재배정 (T3-77, 서지우 결정 11/19).** 4번 규칙(취소 확인 뒤 재배정)을 그대로 쓰고, 언제 취소할지만 정한다.
     - **판정.** 아래가 모두 맞는 상태가 기준정보 운영 기준 `AGV 진행 없음 판정 시간`(백엔드 T3-75 경보와 같은 행, 없으면 20초(가정)) 동안 이어진다: 통신 정상, 마지막 state의 `loads` 없음·`driving=false`·`paused=false`, `lastNodeId`가 그대로, 그 AGV의 task가 차체 운반(`BODY_TRANSFER`) 또는 키트 공급(`KIT_SUPPLY`)의 `ASSIGNED`·`TO_PICKUP`. 하나라도 깨지면 다시 잰다. FMS가 그 AGV에 order를 보낸 때와 통신이 끊겼다 돌아온 때도 다시 잰다. 좌표(`agvPosition`)는 FMS가 갖고 있지 않아 쓰지 않는다. 일시정지는 사람이 세운 것이라 제외한다.
     - **처리.** 판정되면 `cancelOrder`를 보낸다. 같은 task·AGV에는 한 번만 보낸다. `FINISHED` 확인(+ `loads` 없음)이면 task를 `BLOCKED`(`ORDER_CANCELLED`)로 두고 다른 AGV에 4번처럼 배정한다(`reason`=`REASSIGN_AGV_STALLED`). 새 AGV는 같은 종류(차체 task는 차체 AGV, 키트 task는 부품 AGV)에서만 고르고, 없으면 `BLOCKED`로 기다린다. AGV가 `FAILED` + `noOrderToCancel`(진행 중 order 없음)로 답하고 그 state가 `loads` 없음·`driving=false`이면 취소 성공과 같이 다룬다(11/18 관찰: AGV는 order를 끝냈는데 FMS는 픽업 전으로 본 경우). 단 AGV의 `lastNodeId`가 그 task의 하역 노드이면 이미 배송했을 수 있어 재배정하지 않는다(사람이 확인). 다른 실패·시간 초과는 재배정하지 않는다.
     - **다른 취소와 구분.** 셀 고장·수동 재배정이 취소를 기다리는 task, 다른 취소가 열려 있는 AGV에는 보내지 않는다. `REASSIGN_AGV_STALLED`는 이 판정으로 취소한 task·AGV 쌍에만 쓴다.
     - **멈췄던 AGV.** 배차 후보에서 뺀다. `driving=true`를 한 번 보고하거나 `lastNodeId`가 바뀌면 다시 후보로 돌린다. 움직이지 않으면 FMS를 다시 켤 때까지 빠져 있다(`[확인 필요]` 사람이 풀어 주는 통로는 없다).
     - **범위 밖.** 적재 중인 AGV(백엔드 T3-75 경보로 사람이 확인).
  5. **state로 이전 메시지 구분.** AGV는 state에 현재 수락한 `orderId`와 `orderUpdateId`를 담고, 거절된 order의 값은 바뀌지 않는다. FMS는 `serialNumber`, `orderId`, `orderUpdateId`가 모두 현재 시도와 같은 state만 그 시도의 결과로 본다. `orderId`만 비교하지 않는다. 같은 `orderId`에서 `orderUpdateId`가 더 작은 state는 이전 시도의 늦은 메시지이므로 무시한다. 취소 확인은 위 일치에 더해 요청한 `actionId`의 `cancelOrder`가 `FINISHED`이어야 한다. order가 거절되면 `errors`에 `orderUpdateError` 또는 `orderError`가 담긴다. `[확인 필요]` 시뮬레이터는 거절 사유(과거 update, 진행 중, sequence 불일치, 다른 주문으로 전환됨)를 모두 `orderUpdateError`로 보내고 사유는 `errorDescription` 문자열뿐이다. FMS는 이 문자열을 파싱하지 않는다.
  6. **점유 대기와 진행 중 갱신 (T3-42, base/horizon 방식).** 교차로·구간 점유는 order의 확정(`released`) 범위로 나눠 관리한다. 근거: 시뮬레이터 PR #89 `docs/design/agv-order-execution.md`(main)와 PR #77 코멘트(2026-11-18, 시뮬레이터 담당). **상태: 합의됨, 시뮬레이터 PR #89 병합됨(12e7850).** FMS는 아직 base/`horizon` 형식의 order를 보내지 않고, FMS 구현은 T3-42에서 한다. 이전 `[확인 필요]`(stitching 여부)는 이 합의로 해소했다.
     - 처음 order부터 `released=false`인 `horizon` 구간을 포함해 보낸다. 전 구간을 `true`로 보낸 order는 마지막 노드에서 완료될 수 있어 대기가 되지 않는다.
     - `released=true`인 base는 연속된 prefix여야 하고, 간선과 도착 노드의 `released`가 같아야 한다. 이미 `true`인 base는 바꾸지 않는다(바꾸려면 취소 후 새 `orderId`).
     - 갱신은 같은 `orderId`에 더 높은 `orderUpdateId`다. 첫 노드는 기존 마지막 base 노드(앵커)이고 그 `nodeId`, `sequenceId`, `actions`는 그대로 복사한다. 이후는 `horizon`을 바꾸거나 다음 구간을 `true`로 확정한다. 과거 전체 경로 재전송은 거절한다. `sequenceId`는 노드 짝수·간선 홀수로 이어진다.
     - AGV는 `released=false` 간선에 들어가지 않고 마지막 base 노드에서 기다리며 `nodeStates`·`edgeStates`에 `horizon`과 `released` 값을 보고한다. 그래서 `driving=false`만으로 완료로 보지 않는다. FMS가 다음 구간을 `true`로 확정한 update를 보내면 AGV가 이동을 재개한다. 교차 구간 예약·해제는 FMS가 한다.
     - 시뮬레이터는 `--handling-mode explicit`으로 실행한다.
     - 진행 중 다른 `orderId`, 이미 `true`인 base 변경, 복귀 후 취소 확인 전 update는 거절한다.
     - 점유 대기 중인 task는 `fms/task`의 `BLOCKED` + `block_cause`(§3.7)로 알린다.
- fixture `docs/design/fixtures/agv-state.json`은 **적재 중 취소가 끝난 상태**의 예시다(`nodeStates`·`edgeStates`가 비어 있고 `loads`가 남아 있음). 정상 완료는 마지막 노드에서 내린 뒤 `loads`도 비어 있다.
- `version`은 `2.1.0`. `timestamp`는 UTC(`YYYY-MM-DDTHH:mm:ss.ffZ`). 받는 쪽은 `serialNumber` + `headerId` + `timestamp`로 중복을 막는다(`msg_id`가 없으므로). `headerId`만 보면 AGV를 다시 켰을 때 0부터 다시 세므로 새 메시지를 중복으로 버린다(T3-8 decision D-029).
- `loads[].loadType`은 차체 `BODY`, 키트 `KIT`. `[확인 필요]` 부품 AGV의 KIT 적재 보고(시뮬레이터 #92, 74c155a): 화물은 하나만 보유하고 `loadId`는 `body_no`를 알면 그 값, 없으면 `task_id`다(FMS KIT 작업의 `body_no`는 `null`이라 보통 `task_id`). 키트 종류·수량(`kit_code`·`qty`)은 `loads`가 아니라 `fms/task`에서 관리한다. 근거: `docs/design/agv-kit-load.md`(main). `agvPosition.mapId`는 `plant-east`.
- instantActions는 `stopPause`, `startPause`, `cancelOrder`만 쓴다.

### 3.10 수동 재배정 명령 `fms/reassign-request`, `fms/reassign-result` (동결(11/20) 뒤 후속, 제안)

관제 요원이 task를 다른 AGV로 옮기는 명령이다. 화면은 REST `POST /api/tasks/{task_id}/assignments`(§4)로 요청하고, OnTrack이 이 토픽으로 FMS에 전달한다. FMS의 결과는 성공이면 기존 `fms/assignment`(`reason`=`MANUAL`, `prev_agv_id`=이전 AGV)와 `fms/task`로, 거절이면 `fms/reassign-result`로 돌아온다. **토픽 이름은 제안이다**(`[확인 필요]` 서지우·FMS 담당과 합의).

```json
{"msg_id":"...","ts":"...","task_id":"T-000123","agv_id":"AGV-B02","expected_revision":7,"requested_by":"20250001"}
{"msg_id":"...","ts":"...","request_msg_id":"(요청의 msg_id)","task_id":"T-000123","result":"REJECTED","reject_code":"TASK_NOT_REASSIGNABLE","detail":"이미 COMPLETED"}
```

- **요청 필드:** `task_id`, `agv_id`(옮길 AGV), `expected_revision`(화면이 본 task의 `revision`, 없으면 검사하지 않음), `requested_by`(요청한 사번, 감사 로그용 `[확인 필요]` 이 값을 FMS에 보내도 되는지). QoS 1, retained 아님.
- **중복:** 받는 쪽은 `msg_id`로 중복을 막는다(§1). 같은 `msg_id`가 다시 오면 다시 재배정하지 않고 이전 결과를 다시 보내지 않아도 된다. 새로 요청하려면 새 `msg_id`를 쓴다.
- **검사:** `expected_revision`이 있고 현재 task의 `revision`과 다르면 거절한다(`STALE_REVISION`). 그 사이에 task가 바뀌었기 때문이다.
- **실행 규칙:** 거절 사유가 없으면 FMS는 §3.9 규칙 4를 그대로 따른다. 기존 AGV를 취소(`cancelOrder`) `FINISHED`와 `loads=[]`로 확인한 뒤 새 AGV에 같은 `orderId`로 order를 보낸다(`sequenceId` 0부터, `orderUpdateId`는 기존 시도보다 큰 값). 적재 중이면 거절한다.
- **거절 사유 `reject_code`:** `TASK_NOT_FOUND`, `TASK_NOT_REASSIGNABLE`(`COMPLETED`·`FAILED`·`CANCELLED`), `AGV_NOT_FOUND`, `AGV_NOT_AVAILABLE`(통신 끊김·작업 중·일시정지 등), `LOADED`(기존 AGV 적재 중), `CANCEL_PENDING`(취소 확인 전), `STALE_REVISION`, `SAME_AGV`(지금 맡은 AGV와 같음). 목록은 제안이다(`[확인 필요]`).
- **통신 끊긴 AGV의 task:** §3.9 4-1 조건(판정 5초 + 재배정 대기 10초, 마지막 state의 적재 조건)을 만족할 때만 수동 재배정을 받는다. 그 전에는 `AGV_NOT_AVAILABLE`이다(`[확인 필요]` 관제 요원이 대기 시간 전에 강제로 옮길 수 있게 할지).
- **REST와 이어지는 방식 (`[확인 필요]`):** OnTrack은 요청을 보낸 뒤 `fms/reassign-result` 또는 `fms/assignment`를 기다려 REST에 답할지(동기), 바로 `202`로 답하고 결과를 `/topic/tasks`와 `/topic/alerts`로 알릴지(비동기) 정해야 한다. 응답 시간 상한과 FMS가 아무 답도 안 할 때의 처리도 같이 정한다.
- **권한·감사:** OPERATOR 이상(§5). 감사 로그 연결은 후속 작업이다(§5).

## 4. OnTrack REST API와 WebSocket

Vue는 REST로 처음 화면을 채우고, 그 뒤 변화는 WebSocket으로 받는다. 인증은 세션 + CSRF(ADR-0003). 목록 응답은 `{"items":[...],"total":n}` 형식.

- 설비·구역·AGV 목록은 **기준정보의 항목 전부**를 내보낸다. 메시지를 아직 못 받은 것은 상태가 `null`이다(3D 화면이 기준정보 전체를 그려야 해서, 11/16 결정). 필드와 예시는 `docs/api/tracking.md`.

| 메서드 | URL | 하는 일 | 최소 권한 |
| --- | --- | --- | --- |
| POST | `/api/auth/login` | 로그인 | 모두 |
| POST | `/api/auth/logout` | 로그아웃 | OPERATOR |
| GET | `/api/auth/me` | 내 정보와 역할. 화면은 이걸로 버튼을 숨김 | OPERATOR |
| GET | `/api/equipments`, `/api/equipments/{equip_id}` | 설비 목록·상세(현재 상태, 최근 이벤트 20개) | OPERATOR |
| GET | `/api/zones` | 메인 라인·BF 구역 상태(IN, M1~M5, BF) | OPERATOR |
| GET | `/api/vehicles`, `/api/vehicles/{body_no}` | 차량 목록·공정 이력 | OPERATOR |
| GET | `/api/agvs`, `/api/agvs/{agv_id}` | AGV 목록·상세(위치, 배터리, 현재 task = `order_id`) | OPERATOR |
| GET | `/api/kit-stocks` | 셀 키트 재고 목록(재고 기준 조합 전부, `qty` = 마지막 `stock`). 응답 모양은 `docs/api/tracking.md` (T3-64) | OPERATOR |
| GET | `/api/tasks`, `/api/tasks/{task_id}` | task 목록 (`?status=`, `?agv_id=`)·상세. 응답 모양은 `docs/api/tracking.md` (T3-26) | OPERATOR |
| POST | `/api/tasks/{task_id}/assignments` | 수동 재배정 `{"agv_id":"AGV-B02"}`. OnTrack이 §3.10 `fms/reassign-request`로 FMS에 전달(동결(11/20) 뒤 후속, 제안) | OPERATOR |
| GET | `/api/recommendations`, `/api/recommendations/{id}` | 정지 권고·경보 목록·상세(`?status=`, `type`으로 구분. `docs/api/alerts.md`) | OPERATOR |
| POST | `/api/recommendations/{id}/acknowledgements` | 권고·경보 확인. 이미 확인·해제면 409 `CONFLICT` | OPERATOR |
| GET | `/api/line-margins`, `/api/line-stop-causes` | 정지 위험 여유시간 이력(5초 간격, `?from=&to=` 24시간 이하)·원인별 집계(`calc.worst.primary_cause`, 31일 이하). `docs/api/line-margins.md` (T3-100) | OPERATOR |
| POST | `/api/plans` | 투입 계획 CSV 업로드 → 검증 결과 반환, 발행 전 상태 | OPERATOR |
| POST | `/api/plans/{plan_id}/releases` | 검증된 계획 발행 → MQTT `plan/released` | OPERATOR |
| GET | `/api/plans` | 계획 목록과 진행률 | OPERATOR |
| POST | `/api/master-data/imports?dry_run=true` | 기준정보 Excel 검증만(반영·알림 없음). `docs/api/master-data-admin.md` 3.5 (T3-24) | ADMIN |
| POST | `/api/master-data/imports` | 기준정보 Excel 업로드 → 검증 → 반영(`If-Match` 버전 필수, 다르면 409). 구간 거리표 자동 재계산은 아직 없음 (T3-24) | ADMIN |
| GET | `/api/master-data/{sheet}` | 기준정보 조회 (`stations`, `nodes`, `edges`, `routes`, `routing`, `settings` 등) | OPERATOR |
| GET | `/api/master-data/export` | 활성 기준정보 XLSX 다운로드 (**T3-11 제안**, 범위·경로 프론트 합의 필요) | ADMIN |
| GET, POST, PATCH | `/api/users`, `/api/users/{employee_no}` | 관제 요원 목록(`?page=&size=`)·생성·활성 상태 변경(역할 변경 없음: ADMIN 1명). 상세 `docs/api/auth.md` | ADMIN |
| GET | `/api/audit-logs` | 기준정보 성공 변경 이력 `{items,total}`. 수행자·시각·행위·대상·적용 버전, 최신순. 상세 `docs/api/master-data-admin.md` "감사 이력 조회" | ADMIN |

기준정보 내보내기 제안(T3-11): 로그인 세션으로 요청하며 GET이므로 CSRF 헤더는 필요 없다.
성공은 `200`, `Content-Type: application/vnd.openxmlformats-officedocument.spreadsheetml.sheet`,
`Content-Disposition: attachment; filename="ontrack-master-data.xlsx"`와 XLSX 바이너리다.
미인증은 `401 UNAUTHENTICATED`, OPERATOR는 `403 FORBIDDEN`, 생성 실패는 기존 공통 JSON 오류 형식을 쓴다.
클라이언트는 성공 시 Blob으로 저장하고 오류 시 JSON을 읽는다. 현재 같은 출처 배포를 기준으로 한다.

공개 JSON 조회 11개와 달리 내보내기는 원본 16개 전체를 **임시 범위**로 구현한다.
시트 순서: 구역, 노드, 간선, 스테이션, 설비, 태그, AGV, 사양, 라우팅, 키트, 재고 기준,
공통 코드, 운영 기준, 투입 계획, 운반 구간, 구간 거리표(`MasterDataSheets.ALL` 순서).
열 순서는 기준정보 JSON의 `columns` 메타데이터를 기준으로 고정하며, 행은 활성 조회 서비스 순서(DB에서는 `row_no`)다.
DB 모드는 DB 현재 값, 메모리 모드는 활성 데이터셋 값을 쓴다. 문자열은 식별자의 앞자리 0과 `=`를 그대로 보존하고,
숫자는 숫자 셀, null은 빈 셀로 쓴다. 기존 JSON 조회 및 POST 업로드 계약은 바꾸지 않는다.
화면 설계서와 Jira에는 내보내기 범위·수정 후 재업로드 요구가 없으므로 확정 전 프론트 합의가 필요하다.
서버 업로드 파서는 T3-24에서 구현했다(`POST /api/master-data/imports`, 내보내기 → 검증 16개 시트 왕복을 테스트로 확인). 업로드 파일은 하나 5 MiB(5,242,880바이트)까지, 넘으면 `413 PAYLOAD_TOO_LARGE`(투입 계획 CSV도 같다).

**투입 계획 검증 규칙 (POST /api/plans)**

- 입력은 multipart `file`의 CSV다. Excel 파일 업로드는 이번 범위에서 제외한다.
- CSV `planned_start`는 실제로 존재하는 `HH:mm:ss` 시각(예: `09:00:00`) 또는 빈 값만 허용한다. 날짜·시간대가 포함된 값, 초가 없는 값, `24:00:00` 같은 잘못된 시각은 행 오류다.
- CSV `priority`는 `보통`, `긴급`만 허용한다. 빈 값과 다른 값은 행 오류다.
- MQTT 변환: 저장된 최초 업로드 시각을 KST로 변환한 날짜에 `planned_start` 시각을 붙여 `2026-11-16T09:00:00+09:00`처럼 보낸다. 빈 값은 JSON `null`이다. 발행일이 다음 날이거나 같은 파일을 중복 업로드해도 최초 업로드 날짜를 유지한다.
- MQTT `priority`는 `보통` → `0`, `긴급` → `1`로 변환한 JSON 숫자다. §3.6 본문 형식으로 `ontrack/v1/plan/released`에 retained, QoS 1로 발행한다.
- 읽을 수 있는 모든 행을 끝까지 검사한다. 오류는 `400 PLAN_INVALID`의 `errors[{row, field, reason}]`에 모두 담고, 하나라도 있으면 계획을 저장하지 않는다(§6).
- CSV 열: `plan_id, seq, spec, qty, planned_start, priority, note` (기준정보 투입 계획 시트와 같음).
- `spec`은 기준정보 사양 시트에 있어야 한다.
- `qty`는 1 이상 정수, `seq`는 겹치지 않아야 한다.
- 빈 파일, 열 이름이 다른 파일은 거부한다. 틀린 행은 행 번호와 이유를 모두 돌려준다.
- 같은 파일을 두 번 올리면 계획이 두 개 생기지 않는다 (파일 해시로 확인).

**WebSocket**

- 주소: `/ws` (STOMP, SockJS 없음). 로그인 세션이 있어야 연결된다(없으면 연결 요청이 401). 다른 출처의 페이지에서는 연결할 수 없다.
- 채널: `/topic/equipments`, `/topic/zones`, `/topic/agvs`, `/topic/tasks`, `/topic/vehicles`, `/topic/kit-stocks`, `/topic/alerts`, `/topic/master-data`.
- `/topic/kit-stocks`는 현재값이 바뀐 셀 키트 재고 1건(`GET /api/kit-stocks` 항목과 같은 모양)이다 (T3-64).
- `/topic/master-data`는 기준정보 새 버전 적용 알림 `{"version","applied_at"}`만 보낸다. 화면은 받으면 기준정보를 다시 조회한다 (T3-24).
- 메시지 내용은 같은 이름의 REST 상세 응답과 같은 모양(목록 항목도 같은 모양). Vue는 받은 것을 목록에 덮어쓴다. `/topic/zones`는 상세 API가 없으므로 목록 항목 모양.
- AGV 위치는 서버가 AGV마다 초당 2번까지만 보낸다. 화면은 그 사이를 보간해서 그린다 (AGENTS.md §8).

**정지 권고 규칙 (11/16 결정)**

OnTrack은 매초 아래 여유를 계산하고, 단계에 따라 `LINE_STOP_RISK` 경보를 `/topic/alerts`로 보낸다. 설비를 멈추는 것은 권고를 본 사람이 작업자 HMI에서 한다.

```text
여유     = T_full − T_clear
T_full  = (BF 칸 수 − 점유 칸 수) × 택트 + t_next
T_clear = max(ETA_agv→BF, ETA_cell_ready)
```

- `t_next`: 다음 차가 M5를 나올 때까지 남은 시간.
- `ETA_agv→BF`: BF 슬롯이 비기까지의 시간. **BF 픽업을 맡은 AGV가 있으면 그 task의 `pickup_eta_s`**(§3.7, 여럿이면 가장 작은 값)를 쓴다. 유효한 담당 AGV가 없으면(없음, 값이 `null`, 30초 넘게 오래됨, 통신 끊김, 진행 없음, 상태 모름) 가장 가까운 쉬는 차체 AGV의 빈 차 이동 시간(구간 거리표)을 쓰고 원인에 "확인 필요"를 적는다(T3-87). `eta_s`(최종 배송 완료)는 쓰지 않는다.
- `ETA_cell_ready`: BF 맨 앞 차의 목적 셀(S4 대체 포함)이 차를 받을 수 있게 되는 예상 시간. AGV가 와도 내려놓을 셀이 없으면 BF는 비지 않기 때문이다. 셀이 고장이면 무한대로 보고 바로 권고한다.
- **셀 키트 결품 (T3-93):** 셀에 차가 도착했는데 시작(`START`)하지 않았고 그 차 사양 키트(기준정보 키트 시트)의 그 셀 재고(마지막 키트 이벤트의 `stock`)가 0 이하이면 결품이다. 그 셀의 준비 시간은 **키트 공급 도착 예상 + 셀 사이클**이다(키트가 와야 시작하고, 시작 뒤 사이클만큼 더 있어야 셀이 빈다). 공급 도착 예상은 그 셀·키트로 가는 끝나지 않은 `KIT_SUPPLY` task의 `eta_s`다(§3.7: 키트 task의 최종 배송 완료 = 키트 하역 스테이션 도착이라 이 용도에 맞다. 받은 값 그대로, 적재·하역 시간 없음). 여러 개면 빠른 순으로 `qty`를 더해 재고가 1개 이상이 되는 task. 공급 task가 없거나 수량이 모자라면 그 셀은 무한대(확정), task는 있는데 `eta_s`를 믿을 수 없으면(값 없음·30초 넘은 값·`PLANNED`·`BLOCKED`·담당 AGV 통신 끊김·상태 모름) 무한대 + 모름(아래 `UNKNOWN`). 키트 이벤트를 아직 못 받은 셀·키트(재고 기준의 `init_stock`만 있음)는 결품으로 보지 않고 셀 사이클로 계산한다. 이미 시작한 차는 재고가 0이어도 결품이 아니다. 차가 없는 셀은 재고가 0이어도 차를 내려놓을 수 있어 결품으로 보지 않는다.
- **단계:** 여유 < 124초(1택트) → WARNING(주의 표시). 여유 < 0 → CRITICAL(정지 권고, 확인 필요).
- **해제:** 여유 ≥ 154초(1택트 + 30초)인 상태가 10초 이어지면 해제. 경계값 근처에서 경보가 깜빡이지 않게 하기 위해서다.
- **재시작 직후:** 차체 AGV마다 실시간 state를 한 번 받을 때까지(최대 통신 끊김 판정 시간 5초) 판정하지 않는다. 복구한 AGV는 작업 여부를 모르기 때문이다. 기본 경보는 막지 않는다.
- **무한대 두 가지:** `T_full`이 무한대(메인 라인에 차가 없어 BF가 찰 일이 없음)면 안전, `T_clear`만 무한대(BF를 비울 수 없음)면 위험이다. 둘 다 남은 초는 `null`이라 응답에 `margin_state`(`NUMBER`·`CANNOT_CLEAR`·`NO_RISK`·`UNKNOWN`)를 같이 준다. 둘 다 무한대면 안전 쪽(`NO_RISK`)이다.
- **판단 불가 `UNKNOWN` (T3-87 4번, 11/20 승재 검토):** `T_clear`가 무한대인데 AGV 쪽에 모르는 것(통신 끊김·받은 적 없음·작업 여부 모름·위치 모름·BF 픽업 담당 ETA 무효)이나 셀 쪽에 모르는 것(결품 셀의 키트 공급 ETA 무효, T3-93)이 섞이면 비움 불가를 확정하지 않고 `UNKNOWN`이다. 한쪽이라도 모름 없이 무한대면(목적 셀이 모두 고장·공급 없는 결품, 또는 올 차체 AGV가 확정적으로 없음) 독립적인 확정 근거라 `CANNOT_CLEAR`를 유지한다. 통신 끊김 AGV는 대응 후보에서만 뺀다. 새로 열면 WARNING, 이미 열려 있으면 단계를 낮추지 않는다(CRITICAL 유지). `UNKNOWN`인 동안은 해제하지 않고, 유효한 자료가 돌아와 해제 조건(여유 ≥ 154초가 10초)을 다시 채워야 해제한다. 경보 확인(ACK)은 이 규칙을 바꾸지 않는다. 화면은 "관리자 확인 필요"로 보인다.
- **메시지:** 남은 초, 원인 후보(셀 고장, 키트 결품(`KIT_SHORTAGE`, 예 `결품: S2 키트 0개, 공급 중 5개 · AGV-P01 도착 40초`, 공급 task가 없으면 `· 공급 작업 없음`), 차체 AGV 부족(충전·통신 끊김 포함), 목적 셀 만차), 조치 제안(S4 대체 투입, 실행할 수 없으면 그 이유, 진행 없음 AGV의 현장 확인 등). 어떤 AGV를 BF로 보낼지는 FMS가 정하므로 "유휴 AGV 우선 배정"은 권하지 않는다(T3-88).
- 같은 원인이면 열려 있는 권고 하나를 갱신한다. 실제로 BF가 차고 M5가 막히면 권고가 아니라 라인 상태 경보(`BLOCKED`)로 바뀐다.
- 기준값은 기준정보 운영 기준 시트에 있다 (택트 124초 기준).

**검사 라인 대기 정지 권고 (11/16 결정)**

셀에서 차가 오지 않아 검사 라인이 오래 놀 것 같으면 OnTrack이 `/topic/alerts`로 `INSPECTION_IDLE` 권고를 Vue에 보낸다. 메인 라인 정지 권고와는 별개다. 지금은 Vue에만 띄우고, 작업자 HMI 화면으로 보내는 경로는 필요해지면 더한다.

```text
다음 차 도착 = min( 셀 사이클 − 셀 작업 경과 + 셀→Q1 운반 거리 ÷ 적재 속도 )   ← 셀에서 작업 중인 차
             ∪ ( BF→Q1 운반 거리 ÷ 적재 속도 )                                 ← 셀이 없는 CHASSIS
```

- 다음 차 도착이 `검사 라인 대기 정지 기준`보다 길면 정지 권고, `인버터 가속 시간 + 검사 라인 재가동 여유` 안으로 들어오면 재가동 권고.
- 기준값은 기준정보 운영 기준 시트 33~34행이다. 값은 11/17 현업 피드백에서 정한다.
- 권고를 본 사람이 작업자 HMI(안 되면 Node-RED)로 `Q-CV1`을 멈추고, 관제에는 `equip/Q-CV1/status`가 `STOP`으로 보인다.
- 계산에 쓰는 값: 셀 START 시각(`vehicle/event`), 셀 사이클(구역 시트), 운반 거리(운반 구간 시트), 적재 속도(운영 기준 시트).

## 5. 권한표

역할은 2개다(11/16 결정). ADMIN은 OPERATOR의 권한을 모두 가진다. 서버가 URL마다 권한을 확인하고, 화면은 버튼만 숨긴다. 화면에서 숨기는 것만으로는 막을 수 없기 때문이다.

| 할 수 있는 일 | OPERATOR | ADMIN |
| --- | --- | --- |
| 3D 관제·설비·AGV·task 보기 | O | O |
| 정지 권고·경보 확인 | O | O |
| task 수동 재배정 | O | O |
| 투입 계획 업로드·발행 | O | O |
| 변경 이력(감사 로그) 보기 | | O |
| 기준정보 업로드 | | O |
| 사용자 만들기·비활성화 | | O |
| 고장·시나리오 주입(시험·시연용) | | O |

- **누구인가:** OPERATOR = 관제 요원(현장 관제, 계획 발행). ADMIN = 시스템 관리자. 정확히 1명이고 비활성화할 수 없다(T3-6 규칙).
- **왜 2개인가:** 4개(조회·관제 요원·책임자·관리자)는 시연에서 차이를 보여 줄 장면이 적고, 책임자만 하는 일이 계획 발행과 수동 재배정뿐이었다. 서버가 URL마다 역할을 확인하므로 나중에 늘려도 이 표와 설정만 바꾸면 된다.
- **로그인 ID:** 사번 8자리 숫자(앞자리 0 유지). 처음 관리자는 환경 변수로 한 번 만든다(T3-6 로그인 작업).
- **테스트 계정:** OPERATOR 사번 하나 이상, ADMIN은 처음 관리자 계정. 비밀번호는 `.env`에만 두고 커밋하지 않는다.
- **거부 응답:** 로그인 안 함 = 401, 권한 없음 = 403. 둘 다 6장의 오류 형식으로 보낸다.
- **감사 로그:** 재배정, 권고 확인, 계획 발행, 기준정보 반영, 역할 변경은 누가·언제·무엇을 남긴다.
- **T3-24 구현 범위:** `/api/audit-logs`는 서버에서 ADMIN을 확인한다(미로그인 401, OPERATOR 403). DB의 커밋된 기준정보 IMPORT와 행 삭제 EDIT만 연결한다. dry-run·무변경·실패·충돌·롤백·초기 FILE 적재는 제외한다. 버전 행 재사용으로 중복 노출하지 않으며 행 삭제 대상은 시트/행 키다. 메모리 모드는 영속 조회 미지원(빈 목록). 계획 발행·사용자 변경·권고 확인·재배정 감사 연결은 후속 작업이다.
- **작업자 HMI:** 설비 쓰기는 작업자 HMI의 자체 권한을 따른다. OnTrack 권한과 연동하지 않는다.

## 6. 오류 응답과 미정 사항

REST 오류는 전역 예외 처리기에서 아래 한 가지 형식으로 보낸다 (AGENTS.md §5). Spring Security가 직접 보내는 401·403과 서블릿 컨테이너가 넘기는 오류(`/error`)도 같은 형식이다(T3-11). `errors`는 입력 검증에서만 채우고 그 밖에는 `[]`다. 입력 검증 항목은 `{"field","reason"}`, 파일 행 검증(투입 계획 등)은 `row`를 더한다. 로그인 오류도 이 형식으로 보낸다(T3-6에서 맞춤).

```json
{"status":400,"code":"PLAN_INVALID","message":"투입 계획에 틀린 행이 2개 있습니다","errors":[{"row":3,"field":"spec","reason":"없는 사양 S9"}],"ts":"2026-11-16T10:15:30+09:00"}
```

| code | status | 언제 |
| --- | --- | --- |
| `UNAUTHENTICATED` | 401 | 로그인 안 함 |
| `FORBIDDEN` | 403 | 역할 권한 없음 |
| `NOT_FOUND` | 404 | 없는 설비·AGV·task·계획 |
| `PLAN_INVALID` | 400 | 투입 계획 검증 실패 |
| `MASTER_DATA_INVALID` | 400 | (쓰지 않음) 기준정보 검증 실패는 `VALIDATION_ERROR` + `errors[{sheet,row,field,reason}]` (`docs/api/master-data-admin.md` 3.4·3.5, T3-24) |
| `PAYLOAD_TOO_LARGE` | 413 | 업로드 파일이 5 MiB(5,242,880바이트)를 넘음 (T3-24) |
| `CONFLICT` | 409 | 이미 발행된 계획 재발행, 완료된 task 재배정 |
| `VALIDATION_ERROR` | 400 | 요청 값 형식 오류 (사번 형식, 비밀번호 규칙 등) |
| `INVALID_CREDENTIALS` | 401 | 로그인 실패. 없는 사번·틀린 비밀번호를 구분하지 않는다(비활성 계정이어도 비밀번호가 틀리면 이것) |
| `ACCOUNT_DEACTIVATED` | 401 | 사번·비밀번호는 맞지만 비활성 계정. 비밀번호를 통과한 요청에만 알려 준다 (T3-6 추가, 팀 확인 필요) |
| `ADMIN_ALREADY_LOGGED_IN` | 409 | ADMIN이 다른 브라우저에서 이미 로그인 중(ADMIN 활성 세션 1개) (T3-6 추가, 팀 확인 필요) |
| `USER_NOT_FOUND` | 404 | 없는 사번으로 사용자 변경 |
| `USER_ALREADY_EXISTS` | 409 | 이미 있는 사번으로 계정 생성 |
| `ADMIN_OPERATION_NOT_ALLOWED` | 403 | 관리자 계정 비활성화 등 허용하지 않는 관리 작업 |

**미정·확인 필요**

- [x] T3-6 `Role`의 `USER`를 `OPERATOR`로 바꿨다(코드·DB 값·문서). 기존 DB 변환은 `docs/design/users-schema.md`.
- [x] 사용자 관리 URL을 `/api/users`로 맞췄다(`/api/admin/users`·`PATCH .../active` 없앰). `{id}`는 사번, PATCH 본문은 `{"active":bool}`.
- [x] 401 코드 이름을 `UNAUTHENTICATED`로 맞췄다.
- [ ] `GET /api/master-data/{sheet}` 구현(T3-11)의 확정 대기: 허용 시트 11개(`zones`, `stations`, `nodes`, `edges`, `routes`, `equipment`, `agvs`, `specs`, `codes`, `routing`, `settings`), 응답 `{sheet, sheet_name, rows}`, 모르는 시트 `404 NOT_FOUND`, 적재 전 `200` + 빈 `rows`. 근거와 나머지 항목은 `docs/design/master-data-load.md` 9.4.
- [ ] 로그아웃 최소 권한: 표는 OPERATOR인데 지금은 로그인하지 않은 요청도 `204`다(세션이 이미 끝난 화면이 로그아웃을 눌러도 오류가 나지 않게). 401로 바꿀지 정한다 (T3-11, 조성원).
- [ ] REST JSON도 snake_case(§1)로 맞췄다(T3-6). 화면(mockup)의 로그인·사용자 관리 호출은 아직 camelCase·옛 경로라 프론트 작업에서 바꿔야 한다.
- [ ] AGV 게이트웨이(Node-RED)가 VDA 5050 메시지를 그대로 중계만 할지, OnTrack용으로 바꿔 다시 보낼지 정해야 한다. 이 문서는 중계만 한다고 보고 OnTrack이 `uagv/.../state`를 직접 구독한다.
- [ ] OPC UA 노드 이름은 기준정보 태그 시트(`OnTrackFactory/...`)를 따른다. 시뮬레이터와 설비 DAS 담당자가 같은 시트를 보는지 확인한다.
- [ ] `line/{zone_id}/status` 토픽은 이 문서에서 새로 넣었다. 테스트 데이터 문서의 토픽 표에도 더한다.
- [ ] 브로커 인증(사용자/비밀번호)을 화요일 전에 붙일지 정한다.
