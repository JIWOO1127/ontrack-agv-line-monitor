# FMS 연동 가이드

대상: OnTrack(계획·화면), 설비 DAS, AGV 시뮬레이터를 만드는 팀원.
기준: **실제 코드**(`fms/src/main`)와 `docs/design/interface.md`. 코드가 읽는 필드만 "필수"로 적었습니다.
상태: 실제 AGV 시뮬레이터와 붙여 본 적 없음 → §7에 미검증을 표시했습니다. 시뮬레이터 담당자에게 확인할 질문은 [`AGV_INTEGRATION.md`](AGV_INTEGRATION.md).

---

## 1. FMS가 하는 일

계획을 받아 차 1대당 task를 만들고, 차가 BF에 도착하면 **가장 가까운 쉬는 차체 AGV**에 order를 보냅니다. AGV가 보내는 state로 task 상태를 올려 가며 `fms/task`로 알립니다.

- 셀 있는 사양(`CARGO`, `PASSENGER`, `WAV`): task 2건 — **leg 1** BF→셀, **leg 2** 셀→검사(Q1)
- 셀 없는 사양(`CHASSIS`): task 1건 — BF→Q1
- 차체 AGV: `AGV-B01`~`B04`(기준정보 `agvs`에서 읽음, 행을 늘리면 코드 수정 없이 늘어남)

## 2. MQTT 토픽

| 토픽 | 방향 | 발행 | 비고 |
|---|---|---|---|
| `ontrack/v1/plan/released` | FMS가 받음 | OnTrack | retained 권장(FMS 재시작 후에도 받음) |
| `ontrack/v1/vehicle/event` | FMS가 받음 | 설비 DAS | `BODY_REGISTERED`, `STEP` |
| `ontrack/v1/equip/{equip_id}/status` | FMS가 받음 | 설비 DAS | 셀 고장·점유 판단 |
| `ontrack/v1/line/BF/status` | FMS가 받음 | 설비 DAS | 저장만 하고 배차에는 아직 쓰지 않음 |
| `uagv/v2/ontrack/{agv_id}/state` | FMS가 받음 | AGV | 1초 + 바뀔 때, **쉬는 중에도** |
| `uagv/v2/ontrack/{agv_id}/connection` | FMS가 받음 | AGV | retained(LWT 권장) |
| `uagv/v2/ontrack/{agv_id}/order` | **FMS가 발행** | FMS | QoS 1, retained 아님 |
| `ontrack/v1/fms/task` | **FMS가 발행** | FMS | task 상태가 바뀔 때 |
| `ontrack/v1/fms/assignment` | **FMS가 발행** | FMS | 배정할 때 |

`instantActions` 토픽은 FMS가 **발행하지 않습니다**(미구현).

## 3. 메시지 예시

### 3.1 FMS가 받는 것

**계획** `plan/released` — `msg_id`·`ts`는 FMS가 읽지 않습니다. 필수: `plan_id`, `version`, `items[].seq/spec/qty`
```json
{"msg_id":"…","ts":"2026-11-16T10:00:00+09:00","plan_id":"PLAN-261116-01","version":1,
 "items":[{"seq":1,"spec":"CARGO","qty":3,"planned_start":"2026-11-16T13:00:00+09:00","priority":0},
          {"seq":2,"spec":"CHASSIS","qty":1,"planned_start":null,"priority":0}]}
```
`spec`은 기준정보 `spec_code`(`CARGO`/`PASSENGER`/`WAV`/`CHASSIS`). 같은 `plan_id`가 다시 오면: version이 낮거나 내용이 같으면 무시, 아니면 **차량이 붙기 전 unit만** 덮어씁니다.

**차량 이벤트 — 등록** `vehicle/event` (필수: `msg_id`, `event_type`, `body_no`, `plan_id`, `plan_seq`)
```json
{"msg_id":"9c1e…","ts":"2026-11-16T10:00:01+09:00","event_type":"BODY_REGISTERED",
 "body_no":"PV5-261116-0003","spec":"CARGO","plan_id":"PLAN-261116-01","plan_seq":1}
```
**`plan_id`·`plan_seq`가 없으면 형식 오류로 버립니다.** 차는 `plan_id`+`plan_seq`로 계획의 unit을 찾아(번호 순) 연결합니다.

**차량 이벤트 — 단계** (필수: `msg_id`, `event_type`, `body_no`, `step_id`, `phase`)
```json
{"msg_id":"7a02…","ts":"2026-11-16T10:00:20+09:00","event_type":"STEP",
 "body_no":"PV5-261116-0003","step_id":"BF","phase":"ARRIVE","result":null,"ng_code":null}
```
FMS가 쓰는 단계: **BF `ARRIVE`**(leg 1 출발), **선택된 셀 `END` + `result=OK`**(leg 2 출발). `phase`는 `ARRIVE`/`START`/`END`, `step_id`는 구역 ID(`BF`, `S1`~`S4`, `Q1`…). `NG`면 셀 안에서 재작업하므로 leg 2는 기다립니다.

**설비 상태** `equip/{equip_id}/status` (필수: `msg_id`, `equip_id`, `state`)
```json
{"msg_id":"0b6f…","ts":"…","equip_id":"S2-EQ1","state":"RUN","current_body_no":"PV5-261116-0003","alarm_code":null,"source":"OPC_UA"}
```
`state`: `RUN`/`IDLE`/`STOP`/`FAULT`. 설비 ID 앞 구역(`S2-EQ1`→`S2`)이 셀입니다. 그 셀의 설비 중 하나라도 `FAULT`면 **고장**, `current_body_no`가 있는 설비가 있으면 **사용 중**으로 봅니다. 상태를 한 번도 못 받은 셀은 정상·비어 있음으로 봅니다.

**AGV state** `uagv/v2/ontrack/{agv_id}/state` — FMS가 읽는 필드만: `orderId`, `lastNodeId`, `driving`, `batteryState.batteryCharge`, `errors`(개수), `nodeStates`, `edgeStates`, `actionStates`
```json
{"headerId":1024,"timestamp":"2026-11-16T01:15:30.12Z","version":"2.1.0","manufacturer":"ontrack","serialNumber":"AGV-B01",
 "orderId":"PLAN-261116-01-1-1-L1","lastNodeId":"D_BF","driving":false,
 "nodeStates":[{"nodeId":"…"}],"edgeStates":[],"actionStates":[],"errors":[],
 "batteryState":{"batteryCharge":64.5}}
```
`agv_id`는 **토픽**에서 읽습니다(메시지의 `serialNumber`가 아니라). **connection**: `{"connectionState":"ONLINE"}` (`ONLINE`/`OFFLINE`/`CONNECTIONBROKEN`).

### 3.2 FMS가 보내는 것

**order** `uagv/v2/ontrack/AGV-B01/order` — 한 task = order 하나, `orderId` = `task_id`. 픽업 노드와 도착 노드가 **한 order 안에** 있습니다.
```json
{"headerId":1,"timestamp":"2026-11-16T02:42:59.955Z","version":"2.1.0","manufacturer":"ontrack",
 "serialNumber":"AGV-B01","orderId":"PLAN-261116-01-1-1-L1","orderUpdateId":0,
 "nodes":[{"nodeId":"D_WB","sequenceId":0,"released":true,"actions":[]},
          {"nodeId":"V_CB2","sequenceId":2,"released":true,"actions":[]},
          "…(중략)",
          {"nodeId":"D_S2","sequenceId":20,"released":true,"actions":[]}],
 "edges":[{"edgeId":"D_WB->V_CB2","sequenceId":1,"released":true,"startNodeId":"D_WB","endNodeId":"V_CB2","actions":[]},
          "…(중략)"]}
```
- 첫 노드 = AGV의 `lastNodeId`. 경로는 `D_WB → … → D_BF(픽업) → … → D_S2(도착)`.
- `actions`는 **비어 있습니다**(적재·하역 액션 미정). `nodePosition`·`horizon`도 없습니다. `edgeId`는 `"{from}->{to}"`입니다(기준정보에 간선 ID 열이 없음).
- `headerId`는 AGV별로 1부터 증가(FMS 재시작 시 다시 1).

**fms/task** (`ontrack/v1/fms/task`) — 주요 필드
```json
{"msg_id":"…","ts":"2026-11-16T11:42:59.957+09:00","task_id":"PLAN-261116-01-1-1-L1","type":"BODY_TRANSFER",
 "body_no":"PV5-261116-0003","from_station":"ST-BF-OUT","to_station":"ST-S2-N",
 "status":"ASSIGNED","agv_id":"AGV-B01","eta_s":113,
 "plan_id":"PLAN-261116-01","plan_seq":1,"unit":1,"leg":1,"spec":"CARGO","priority":0,"block_cause":null}
```
`status`: `PLANNED → ASSIGNED → TO_PICKUP → LOADING → TO_DROPOFF → UNLOADING → COMPLETED` (+ `BLOCKED`; `FAILED`/`CANCELLED`는 계획에서 제거될 때 `CANCELLED`만 발생). `eta_s` = 배정 때 계산한 남은 작업 시간(빈 차 거리÷1.2 + 적재 거리÷1.0, 올림), **갱신 안 함**, `PLANNED`는 `null`, 완료 때 `0`. 이 외에 `source`·`destination`·`vehicle_no`·`ready`·`planned_start`·`revision` 필드도 함께 나갑니다(계약 밖 추가 필드).

**fms/assignment**
```json
{"msg_id":"…","ts":"…","task_id":"PLAN-261116-01-1-1-L1","agv_id":"AGV-B01","prev_agv_id":null,
 "reason":"NEAREST","detail":"가장 가까운 쉬는 AGV (21.6 m)","pickup_distance_m":21.6,"cell":"S2","node_path":["D_WB","…","D_S2"]}
```
`reason`: 기본 셀이 **고장**이라 S4로 갈 때 `REASSIGN_CELL_FAULT`, 그 외 `NEAREST`. (`REASSIGN_AGV_LOST`, `MANUAL`은 **발행되지 않음**.)

> `fms/task`·`fms/assignment`의 `ts`는 계약 §1에 맞춰 `+09:00`입니다. 단 `fms/task`의 `planned_start`는 계획에서 받은 값을 UTC(`…Z`)로 환산해 그대로 보내고, AGV로 가는 VDA order의 `timestamp`도 VDA 관례대로 UTC입니다.

## 4. 정상 운송 흐름 (CARGO, 차 1대)

| # | 보내는 쪽 | 메시지 | FMS 반응 |
|---|---|---|---|
| 1 | AGV | `state`(쉬는 중, `lastNodeId=D_WB`) | 후보로 인식. **state가 한 번도 없으면 후보가 아님** |
| 2 | OnTrack | `plan/released` | task 2건 `PLANNED` 발행 |
| 3 | 설비 DAS | `BODY_REGISTERED`(`plan_id`, `plan_seq`) | 차체 번호 연결(`body_no`) |
| 4 | 설비 DAS | `STEP BF ARRIVE` | 셀 선택, 가장 가까운 쉬는 AGV 선정 → **order 발행**, `ASSIGNED`, `fms/assignment` |
| 5 | AGV | `state`(`orderId`=task, 주행) | `TO_PICKUP` |
| 6 | AGV | `state`(픽업 노드 `D_BF`, `driving=false`, 남은 노드 있음) | `LOADING` |
| 7 | AGV | `state`(`driving=true`) | `TO_DROPOFF` |
| 8 | AGV | `state`(도착 노드 `D_S2`, `driving=false`, 남은 노드 있음) | `UNLOADING` |
| 9 | AGV | `state`(도착 노드, `nodeStates=[]`, `edgeStates=[]`, 액션 모두 완료) | `COMPLETED`, `eta_s=0` |
| 10 | 설비 DAS | `STEP S2 END` + `result=OK` | leg 2 출발 → order(`D_S2 → … → D_Q1`), 5~9와 같은 순서 |

- **보고 1회에 한 단계만** 올립니다. 6~9는 서로 다른 state 메시지여야 합니다.
- CHASSIS는 1~9와 같고 10단계가 없습니다(도착 노드는 `D_Q1`).
- 선택된 셀이 S4(`overflow`)면 10단계의 `step_id`도 `S4`입니다.

## 5. 연동 방법 (역할별)

**AGV 시뮬레이터**
1. 기준정보의 **노드 ID**(`D_WB` 등)를 그대로 사용하고, 시작 위치는 `agvs.home_station`의 노드(`ST-WAIT-B1` → `D_WB`)로 합니다. 모르는 노드는 FMS가 경로를 못 찾아 대기시킵니다.
2. state를 **쉬는 동안에도 5초 안에** 보냅니다(5초 넘으면 통신 끊김, task는 `BLOCKED`). 끊김은 `connection`의 `CONNECTIONBROKEN`(LWT)으로도 알립니다.
3. **픽업 노드에서 멈춰야** 합니다(`driving=false`). order 안에 적재 액션이 없어서, 멈추지 않고 지나가면 task가 `TO_PICKUP`에서 멈춥니다.
4. **완료 표현**: 마지막 노드에서 정지, `nodeStates`·`edgeStates`가 `[]`, `actionStates`가 모두 `FINISHED`(또는 없음), **`orderId`는 다음 order를 받을 때까지 유지**. 완료 즉시 `orderId`를 비우면 `UNLOADING`에서 끝나지 못합니다.
5. `errors`가 비어 있고 `driving=false`일 때만 쉬는 AGV로 봅니다.

**설비 DAS** — §3.1의 형식으로 보내고, `BODY_REGISTERED`에 **`plan_id`·`plan_seq`를 넣습니다**. 셀 설비는 `equip_id`가 `S1-…`~`S4-…`로 시작해야 셀 상태로 인식됩니다.

**OnTrack** — 계획은 `plan/released`로 retained 발행. `fms/task`·`fms/assignment`를 구독해 화면에 씁니다. FMS가 읽지 않는 필드를 더하는 것은 자유입니다.

**직접 시험**(`fms/README.md` §2): `mosquitto_pub`으로 위 순서대로 보내고 `mosquitto_sub -v -t "uagv/v2/ontrack/#" -t "ontrack/v1/fms/#"`로 관찰합니다. 예시 메시지는 `docs/design/fixtures/`.

## 6. ⚠️ 이벤트 형식 불일치: Confluence 「OnTrack 작업지시서」 v3 ↔ `interface.md` §3.5

FMS는 **`interface.md`를 따릅니다.** Confluence 페이지(「OnTrack 작업지시서」, 2026-11-16 08:40 수정 v3)의 이벤트 예시는 아래처럼 다릅니다.

| 항목 | 작업지시서 v3 | `interface.md` §3.5 (FMS가 읽는 형식) |
|---|---|---|
| 이벤트 종류 필드 | `type` | `event_type` |
| 구역 필드 | `zone_id` | `step_id` |
| 단계 구분 | `event` | `phase` |
| 메시지 ID | 없음 | `msg_id` (없으면 FMS가 버림) |
| 시각 | `2026-11-13T09:00:00` (시간대 없음) | `+09:00` 포함 |
| 등록 이벤트의 계획 연결 | `body_no`, `spec`, `ts`뿐 | **`plan_id`, `plan_seq` 포함 (없으면 FMS가 버림)** |

- 작업지시서의 수정 메모에는 "계약 필드 이름과 work_order_event 안내 추가"라고 되어 있으나, 읽은 본문에는 반영되지 않은 것으로 보입니다(문서 변환 과정의 누락 가능성). **어느 쪽이 최신인지는 확인하지 못했습니다.**
- **영향**: 설비 DAS·시뮬레이터가 작업지시서 형식대로 보내면 FMS는 해당 메시지를 형식 오류로 세고 버립니다. 등록이 연결되지 않아 **배차가 시작되지 않습니다.**
- **조치(팀 결정 필요)**: 작업지시서 페이지를 `interface.md`에 맞춰 고치거나, 둘 중 정본을 정해 알려 주세요. 담당: 작업지시서 작성자, 설비 DAS·시뮬레이터 담당.
- 일치하는 부분: `BODY_TRANSFER` Task + `body_no`, S4 유연 셀이 선택되면 8번 단계 구역을 S4로 보는 규칙, NG면 재작업(OK일 때만 셀→검사 출발), CHASSIS는 BF→Q1(셀 단계 없음).

## 7. 미구현·미검증 (표시)

| 구분 | 항목 | 상태 |
|---|---|---|
| ❌ 미구현 | 교차로 점유·대기(S05), 재배정(S06: AGV 끊김·수동·이동 중 셀 고장), 키트 공급(S07)·부품 AGV, 충전·배터리 반영(S08), AGV 대수 비교(S12), 시간 배속(S16), `instantActions` | 코드 없음 |
| ❌ 한계 | `BLOCKED`된 task는 AGV가 돌아오지 않으면 **영구 점유**(타임아웃 없음) | |
| ❌ 한계 | 배차 대기 사유(`NO_IDLE_AGV` 등)와 `INTERNAL_ERROR`를 외부로 발행하지 않음 | |
| ❌ 한계 | `eta_s` 갱신 없음, AGV state의 `headerId` 중복 제거 없음, 이미 출발한 task의 셀 고장 대응 없음 | |
| ⚠️ 미검증 | **실제 AGV 시뮬레이터 연동** — 상태 전이(`A-PRG`)가 시뮬레이터의 실제 state와 맞는지 | **NOT_TESTED** |
| ⚠️ 미검증 | 팀 CI(`fms` 잡 없음) | **NOT_TESTED** |
| ✅ 확인됨 (11/16 최신 이미지) | 최신 코드(`8ff8426`)로 다시 빌드한 컨테이너 + Mosquitto 2.0.22에서 `MosquittoE2ETest` 2개(CARGO 2구간, CHASSIS·CARGO 혼합), `compose.fms.yml` 기동, JDK 21 테스트 | PASS, **가짜** AGV·DAS·OnTrack |
| ✅ 확인됨 (과거 기록, 수정 **이전** 이미지) | 계획→배차→order→상태 전이→완료(2구간), 중복 `msg_id`, 브로커 재시작 후 재연결, SIGTERM 종료 | 실제 Mosquitto 2.0.22 + 컨테이너(CHASSIS 수정 이전 이미지)에서 확인한 기록. 재시작·종료 항목은 최신 이미지로 다시 하지 않았다. **가짜** AGV·DAS·OnTrack |

## 8. 연동 전에 팀이 합의할 것

시뮬레이터 담당자 확인 질문 22개와 예상 불일치 15개는 [`AGV_INTEGRATION.md`](AGV_INTEGRATION.md) §2·§4. 합의 항목은 §5. 특히 아래 셋이 연동의 성패를 가릅니다.

1. **픽업·하역에서 AGV가 서는 방법**(정지 vs 액션 vs order 분리)
2. **완료 표현**(`orderId` 유지, `nodeStates`·`edgeStates` 비움)
3. **`edgeId`**(`"{from}->{to}"` 확정 또는 기준정보에 `edge_id` 열 추가) — 그리고 위 §6의 **이벤트 형식 정본**
