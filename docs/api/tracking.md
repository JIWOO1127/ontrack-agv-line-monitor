# 설비·구역·차량·AGV 조회 API와 WebSocket (T3-8)

- 계약: `docs/design/interface.md` §4(REST·WebSocket)·§5(권한)·§6(오류). 이 문서는 M8 조회 부분의 상세다.
- 결정 기록: `docs/sdd/T3-8-walking-skeleton/decision.md` D-049 이후
- 권한: 모두 **로그인(OPERATOR 이상)**. 로그인 안 하면 `401 UNAUTHENTICATED`(오류 형식은 `docs/api/auth.md`).
- JSON 필드 이름은 **snake_case**. 시각은 ISO-8601, `+09:00`으로 보낸다(소수점 자릿수는 값에 따라 다르다).
- **목록 항목 = 상세 응답 = WebSocket 메시지**, 세 곳이 같은 모양이다. 화면은 REST로 처음 채우고, WebSocket으로 받은 것을 ID로 찾아 덮어쓴다.
- 목록 응답은 `{"items":[...],"total":n}`.

## 엔드포인트

| 메서드 | 경로 | 성공 | 없는 ID |
| --- | --- | --- | --- |
| GET | `/api/equipments` | 200 목록. **기준정보의 설비 전부** | |
| GET | `/api/equipments/{equip_id}` | 200 설비 1대 | 기준정보에 없으면 404 |
| GET | `/api/zones` | 200 목록. **기준정보의 구역 전부**(IN, M1~M5, BF) | |
| GET | `/api/vehicles` | 200 목록. 받은 차량 전부(차체 번호 순) | |
| GET | `/api/vehicles/{body_no}` | 200 차량 1대 | 받은 적 없으면 404 |
| GET | `/api/agvs` | 200 목록. **기준정보의 AGV 전부** | |
| GET | `/api/agvs/{agv_id}` | 200 AGV 1대 | 기준정보에 없으면 404 |
| GET | `/api/tasks` | 200 목록. 받은 FMS task(`?status=`, `?agv_id=`로 거름). T3-26 | |
| GET | `/api/tasks/{task_id}` | 200 task 1건 | 받은 적 없으면(또는 보관 시간이 지나 메모리에서 빠졌으면) 404 |
| GET | `/api/kit-stocks` | 200 목록. **재고 기준 시트의 셀·키트 조합 전부**(셀·키트 순, 지금 기준정보 6개). T3-64 | |

**메시지를 아직 못 받은 설비·구역·AGV**도 목록에 나온다(3D 화면이 기준정보 전체를 그려야 해서, 11/16 결정).
이때 ID 말고는 상태 값이 `null`(설비·구역 `state: null`, AGV `comm_lost: null`), 목록 필드는 `[]`이다. 설비의 `comm_monitored`는 아래 감시 대상 구분을 따른다.
`COMM_LOST`는 "받다가 끊김", `null`은 "한 번도 받지 못함"이다.

없는 ID는 404:

```json
{"status":404,"code":"NOT_FOUND","message":"설비를 찾을 수 없습니다.","errors":[],"ts":"2026-11-16T10:15:30.12+09:00"}
```

## WebSocket

- 주소: `/ws` (STOMP over WebSocket, SockJS 없음). **로그인 세션 쿠키가 있어야 연결된다.** 없으면 연결 요청(HTTP)이 401로 거부된다.
- 다른 사이트(출처가 다른 페이지)에서 연결하면 거부된다. 개발 중에는 Vite가 `/ws`를 백엔드로 넘겨 준다(같은 출처).
- 구독 채널과 메시지(본문 = 아래 JSON 하나, 감싸는 봉투 없음):

| 채널 | 메시지 | 언제 |
| --- | --- | --- |
| `/topic/equipments` | 설비 1대 | 상태 메시지를 반영할 때(1초 재전송 포함), 통신 끊김 판정 때, 설비 이벤트(`equip/{id}/event`)를 반영할 때(T3-47). 설비 값(`data`)만 왔을 때는 보내지 않는다: 다음 상태 메시지 때 최신 `values`가 같이 실린다 |
| `/topic/zones` | 구역 1개 | 라인 상태를 반영할 때, 통신 끊김 판정 때 |
| `/topic/vehicles` | 차량 1대 | 차량 이벤트를 반영할 때 |
| `/topic/agvs` | AGV 1대 | AGV state를 반영할 때. **AGV마다 초당 2번까지**, 그 사이 값은 마지막 것만 |
| `/topic/tasks` | task 1건 (상세와 같은 모양) | `fms/task`를 반영할 때(revision이 올랐을 때만), task가 있는 상태에서 `fms/assignment`를 반영할 때. T3-26 |
| `/topic/kit-stocks` | 셀 키트 재고 1건 (목록 항목과 같은 모양) | 새로 저장된 키트 이벤트가 커밋되어 그 셀·키트의 현재값이 바뀌었을 때만. 같은 `msg_id`, 더 오래된 `ts`, 같은 `ts`의 나중 이벤트는 보내지 않는다. T3-64 |
| `/topic/alerts` | (M9 정지 권고 때) | 아직 보내지 않음 |

- 서버를 다시 켤 때(복구)는 보내지 않는다. 다시 연결하면 REST로 목록을 다시 받는다.
- 같은 값이 다시 올 수 있다(1초 재전송). 화면은 바뀐 것만 다시 그린다(AGENTS.md §8).

## 설비 `equipment`

```json
{
  "equip_id": "S2-EQ1",
  "state": "FAULT",
  "comm_monitored": true,
  "current_body_no": "PV5-261116-0002",
  "alarm_code": "E-102",
  "state_since": "2026-11-16T10:15:31.2+09:00",
  "last_ts": "2026-11-16T10:15:31.12+09:00",
  "last_received_at": "2026-11-16T10:15:31.2+09:00",
  "utilization": 0.75,
  "recent_events": [
    {"from": null, "to": "RUN", "at": "2026-11-16T10:00:00+09:00", "alarm_code": null},
    {"from": "RUN", "to": "FAULT", "at": "2026-11-16T10:15:31.12+09:00", "alarm_code": "E-102"}
  ],
  "values": null,
  "values_ts": null,
  "recent_equip_events": [
    {"event_type": "KIT_CONSUMED", "at": "2026-11-16T10:14:02.5+09:00", "body_no": "PV5-261116-0002",
     "result": null, "ng_code": null, "alarm_code": null, "kit_code": "KIT-S2", "qty": null, "stock": 5},
    {"event_type": "FAULT", "at": "2026-11-16T10:15:31.12+09:00", "body_no": null,
     "result": null, "ng_code": null, "alarm_code": "E-102", "kit_code": null, "qty": null, "stock": null}
  ]
}
```

| 필드 | 뜻 |
| --- | --- |
| `state` | `RUN` 가동, `IDLE` 대기, `STOP` 정지, `FAULT` 고장, `COMM_LOST` 통신 끊김(5초), `null` 받은 적 없음 또는 통신 감시 제외 |
| `comm_monitored` | 설비 통신 감시 여부. 기준정보 `equip_type=충전기`이면 `false`, 그 외(종류 누락 포함)는 `true`. 충전기는 AGV state로 충전 여부를 확인하며 설비 자체 status를 기다리지 않는다 |
| `current_body_no` | 지금 설비에 있는 차체. 없으면 `null` |
| `alarm_code` | 고장 코드. 고장이 아니면 `null` |
| `state_since` | 지금 상태가 시작된 시각(서버 기준) |
| `last_ts` / `last_received_at` | 마지막 메시지에 적힌 시각 / 서버가 받은 시각 |
| `utilization` | 가동률 0~1 = RUN ÷ (RUN+IDLE+STOP+FAULT), 서버가 켜진 뒤 누적(decision D-024). 모르면 `null` |
| `recent_events` | 상태가 바뀐 기록, 오래된 것부터 최근 20개. `from`이 `null`이면 처음 받은 상태 |
| `values` | 마지막 설비 값(`equip/{id}/data`)의 `values` 그대로. 키는 설비마다 다르고 서버는 키를 검사하지 않는다(아래 예시). 값이 `null`이면 그 태그를 못 읽은 것("값 모름")이다. 받은 적 없으면 `null`. **DB에 저장하지 않으므로 서버를 다시 켜면 다음 data가 올 때까지(약 1초) `null`**. T3-47 |
| `values_ts` | 그 data 메시지의 `ts`. `values`가 `null`이면 `null`. 통신이 끊겨도 마지막 값은 남으므로 이 시각으로 오래된 값인지 본다 |
| `recent_equip_events` | 설비가 보낸 이벤트(`equip/{id}/event`, 계약 §3.3). `ts` 순서로 오래된 것부터 최근 20개. `recent_events`(상태 변화)와 다른 목록이다. T3-47 |

`comm_monitored=false`이면 `state`, `current_body_no`, `alarm_code`, `state_since`, `last_ts`, `last_received_at`, `utilization`은 `null`이다. 과거 상태 변화·설비 이벤트 이력은 보존한다. 화면은 통신 감시 제외 설비를 끊김 대수에서 제외하고 충전 여부는 AGV state로 표시한다. 기준정보 재적용 시 감시 대상이 바뀐 설비도 `/topic/equipments`로 전달한다.

`values` 예시. 설비 DAS가 보내는 키(영어 snake_case, `docs/design/das-mapping.md` §8). 위 예시의 S2-EQ1처럼 data를 보내지 않는 설비는 `null`이다.

| 설비 | `values` |
| --- | --- |
| `Q-CV1` (인버터) | `{"set_hz":40.0,"output_hz":40.0,"output_a":1.8,"run_cmd":5057,"run":true}` |
| `S1-PLC1` (PLC) | `{"d200":12345,"count":0}` |

`recent_equip_events` 항목: 모든 항목이 같은 필드를 갖고, 그 `event_type`에 없는 필드는 `null`이다.

| 필드 | 뜻 |
| --- | --- |
| `event_type` | `JUDGMENT` 판정, `FAULT` 고장, `RECOVER` 복구, `KIT_CONSUMED` 키트 사용, `KIT_SUPPLIED` 키트 보충 |
| `at` | 이벤트 메시지의 `ts` |
| `body_no` | `JUDGMENT`·`KIT_CONSUMED`의 차체 |
| `result` / `ng_code` | `JUDGMENT`의 `OK`/`NG`와 NG 코드(NG01~NG07, OK면 `null`) |
| `alarm_code` | `FAULT`의 고장 코드. `RECOVER`는 늘 `null` |
| `kit_code` / `qty` / `stock` | 키트 코드 / 이번 보충 수량(`KIT_SUPPLIED`만) / 사용·보충한 뒤 남은 수량(음수 가능) |

설비 이벤트는 기록만 한다. **설비 `state`는 상태 메시지(`status`)로만 바뀐다**(`FAULT` 이벤트가 와도 `state`는 그대로).

받은 적 없는 설비: `{"equip_id":"CHA-EQ1","state":null,"current_body_no":null,"alarm_code":null,"state_since":null,"last_ts":null,"last_received_at":null,"utilization":null,"recent_events":[],"values":null,"values_ts":null,"recent_equip_events":[]}`
상태 메시지는 없이 data·이벤트만 받은 설비는 `state` 등은 `null`이고 `values`·`recent_equip_events`만 채워진다.

## 구역 `zone`

```json
{
  "zone_id": "BF",
  "state": "RUN",
  "occupied": 1,
  "capacity": 2,
  "stop_reason": null,
  "last_ts": "2026-11-16T10:15:30.12+09:00",
  "last_received_at": "2026-11-16T10:15:30.2+09:00"
}
```

| 필드 | 뜻 |
| --- | --- |
| `state` | `RUN` 가동, `STOP` 정지, `BLOCKED` 막힘, `COMM_LOST` 통신 끊김, `null` 받은 적 없음 |
| `occupied` / `capacity` | 점유 칸 수 / 전체 칸 수. 보낸 값 그대로다. 계약상 BF만 의미가 있고, 메인 라인은 안 보내면 `null`(재생기는 `0`/`0`을 보낸다) |
| `stop_reason` | 정지 이유. 없으면 `null` |

목록 순서는 라우팅 순서(IN, M1~M5, BF).

## 차량 `vehicle`

```json
{
  "body_no": "PV5-261116-0003",
  "spec": "CARGO",
  "plan_id": "PLAN-261116-01",
  "plan_seq": 3,
  "status": "IN_PROGRESS",
  "registered_at": "2026-11-16T10:10:00+09:00",
  "completed_at": null,
  "current_step": "S4",
  "current_phase": "END",
  "reworked": true,
  "rework_count": 1,
  "out_of_order": false,
  "steps": [
    {"step_id": "IN", "round": 1, "arrived_at": "2026-11-16T10:10:00+09:00", "started_at": null,
     "ended_at": "2026-11-16T10:10:05+09:00", "result": null, "ng_code": null, "out_of_order": false},
    {"step_id": "S4", "round": 1, "arrived_at": "2026-11-16T10:20:00+09:00", "started_at": "2026-11-16T10:20:10+09:00",
     "ended_at": "2026-11-16T10:22:10+09:00", "result": "NG", "ng_code": "NG01", "out_of_order": false},
    {"step_id": "S4", "round": 2, "arrived_at": null, "started_at": "2026-11-16T10:22:30+09:00",
     "ended_at": "2026-11-16T10:24:30+09:00", "result": "OK", "ng_code": null, "out_of_order": false}
  ]
}
```

| 필드 | 뜻 |
| --- | --- |
| `spec`, `plan_id`, `plan_seq`, `registered_at` | 등록(`BODY_REGISTERED`)에서 온 값. 등록보다 공정이 먼저 오면 `null`이고 `out_of_order`가 `true` |
| `status` | `IN_PROGRESS` 진행 중, `DONE` 완료(OUT END). 공통 코드 "작업지시 상태" |
| `current_step` / `current_phase` | 가장 최근에 기록된 공정과 그 단계(`ARRIVE`, `START`, `END`). 공정이 없으면 `null` |
| `reworked` / `rework_count` | 재작업한 적 있음 / 재작업 횟수(2회차 이상인 공정 기록 수) |
| `out_of_order` | 순서 이상이 하나라도 있음(START 없이 END 등, decision D-008) |
| `steps` | 공정 기록, 기록된 순서. 같은 공정을 다시 거치면 `round`가 2, 3…(재작업은 `arrived_at`이 `null`). 시각은 메시지에 적힌 시각 |

## AGV `agv`

```json
{
  "agv_id": "AGV-B01",
  "x": 12.5,
  "y": 30.0,
  "theta": 1.57,
  "last_node_id": "N-BF-OUT",
  "driving": true,
  "battery_charge": 82.5,
  "order_id": "T-000123",
  "loads": [{"load_id": "PV5-261116-0003", "load_type": "BODY"}],
  "errors": [],
  "remaining_nodes": 2,
  "remaining_edges": 1,
  "comm_lost": false,
  "last_ts": "2026-11-16T10:15:30.1+09:00",
  "last_received_at": "2026-11-16T10:15:30.2+09:00"
}
```

| 필드 | 뜻 |
| --- | --- |
| `x`, `y`, `theta` | 위치(m)와 방향(rad). AGV가 위치를 안 보냈으면 `null` |
| `battery_charge` | 배터리 % |
| `order_id` | 마지막으로 받은 운반 작업. FMS가 `task_id`와 같게 둔다(계약 3.9). 작업을 끝내도 남아 있을 수 있다(VDA 5050). 작업 중인지는 `remaining_nodes`로 본다. 없으면 `null` |
| `loads` | 싣고 있는 것. `load_type`은 `BODY` 차체, `KIT` 키트 |
| `errors` | VDA 5050 오류 `{"error_type","error_level","error_description"}` |
| `remaining_nodes` / `remaining_edges` | 아직 지나지 않은 주문 노드·엣지 수(VDA 5050 `nodeStates`·`edgeStates` 개수). 0이면 주문을 끝냈다(`order_id`는 남아 있을 수 있다). `null`이면 모름: state에 필드가 없었거나, 서버 재시작 뒤 아직 state를 못 받았다(DB에 저장하지 않음). 정지 권고의 "쉬는 AGV" 판단에 쓴다(계약 3.9). 재시작 직후에는 정지 권고가 차체 AGV state를 한 번씩 받을 때까지 기다린다(decision D-065) |
| `comm_lost` | state가 5초 동안 안 옴. `null`이면 받은 적 없음 |

받은 적 없는 AGV: `{"agv_id":"AGV-P02","x":null,"y":null,"theta":null,"last_node_id":null,"driving":null,"battery_charge":null,"order_id":null,"loads":[],"errors":[],"remaining_nodes":null,"remaining_edges":null,"comm_lost":null,"last_ts":null,"last_received_at":null}`

화면은 AGV 위치가 초당 2번까지만 오므로 그 사이를 보간해서 그린다(계약 §4).

## FMS task `task` (T3-26)

FMS가 보내는 `fms/task`(계약 3.7)와 `fms/assignment`(계약 3.8)를 합친 모양이다. 목록 항목 = 상세 = `/topic/tasks` 메시지.

```json
{
  "task_id": "PLAN-261116-01-1-2-L1",
  "type": "BODY_TRANSFER",
  "status": "TO_PICKUP",
  "body_no": "PV5-261116-0003",
  "plan_id": "PLAN-261116-01",
  "plan_seq": 1,
  "spec": "CARGO",
  "leg": 1,
  "from_station": "ST-BF-OUT",
  "to_station": "ST-S2-N",
  "agv_id": "AGV-B01",
  "eta_s": 48,
  "block_cause": null,
  "revision": 3,
  "assignment": {
    "agv_id": "AGV-B01",
    "prev_agv_id": null,
    "reason": "NEAREST",
    "detail": "가장 가까운 쉬는 AGV (21.5 m)",
    "assigned_at": "2026-11-16T10:15:30.12+09:00"
  },
  "updated_at": "2026-11-16T10:15:31.5+09:00"
}
```

| 필드 | 뜻 |
| --- | --- |
| `task_id` | FMS가 정한 ID. **AGV state의 `order_id`(VDA 5050 `orderId`)와 같다**(계약 3.9). AGV 카드는 `agv.order_id`로 이 task를 찾는다. 형식은 `{plan_id}-{plan_seq}-{unit}-L{leg}`(예 `PLAN-261116-01-1-2-L2` = 계획 1번 줄의 2번째 차, 셀 → 검사 운반). 형식은 FMS의 가정이라 **OnTrack은 이 문자열을 쪼개 쓰지 않는다** |
| `type` | `BODY_TRANSFER` 차체 운반, `KIT_SUPPLY` 키트 공급, `CHARGE` 충전 (계약 3.7) |
| `status` | 공통 코드 "운송 작업 상태": `ASSIGNED` → `TO_PICKUP` → `LOADING` → `TO_DROPOFF` → `UNLOADING` → `COMPLETED`, 막힘 `BLOCKED`, 실패 `FAILED`, 취소 `CANCELLED`. 예정 `PLANNED`(계약)·`REQUESTED`(기준정보 시트)도 받는다. **task는 어느 상태로 처음 와도 새로 만든다**(PLANNED가 먼저 온다고 가정하지 않음, decision D-066) |
| `body_no` | 운반하는 차체. 아직 모르면 `null` |
| `plan_id`, `plan_seq` | 투입 계획과 그 줄 번호 |
| `spec` | 사양 코드(`CARGO` 등) |
| `leg` | 차 한 대의 몇 번째 운반인가. `1` BF → 셀, `2` 셀 → 검사 |
| `from_station` / `to_station` | 기준정보 스테이션 ID. `leg` 1의 `to_station`은 배정 때 셀이 정해지기 전에는 `null`일 수 있다 |
| `agv_id` | 지금 맡은 AGV(`fms/task`의 값). 배정 전이면 `null` |
| `eta_s` | 남은 작업 시간(초, FMS 계산) = 빈 차로 출발지까지 + 실어서 도착지까지. FMS는 배정 때 계산하고 **AGV가 노드를 지날 때마다 다시 계산해, 5초 이상 바뀌면 task를 다시 보낸다**(`fms` `FmsMessages`). 그래서 도착 예상 시각은 그 task를 받은 시각 + `eta_s`다(화면: AGV 카드·3D 목적지 이름표). 끝나면 `0` 또는 `null` |
| `block_cause` | `BLOCKED`일 때 이유(FMS가 보낸 글자 그대로). 아니면 `null` |
| `revision` | FMS가 task를 바꿀 때마다 1씩 올리는 번호. **OnTrack은 받은 것보다 작거나 같은 revision이 오면 반영하지 않는다**(늦게 도착한 옛 상태로 되돌아가지 않게). 64비트 정수라 13자리 값도 받는다(T3-27) |
| `assignment` | 마지막 배정(`fms/assignment`). 받은 적 없으면 `null`. `reason`은 `NEAREST` 가장 가까움, `REASSIGN_CELL_FAULT` 셀 고장 재배정, `REASSIGN_AGV_LOST` AGV 통신 끊김 재배정, `REASSIGN_AGV_STALLED` 진행 없음 재배정(빈 채로 멈춘 AGV, T3-77), `MANUAL` 수동. `prev_agv_id`는 재배정 전 AGV(지금 FMS는 늘 `null`), `assigned_at`은 배정 메시지의 시각. assignment가 task보다 먼저 와도 버리지 않고, task가 오면 붙여서 보낸다 |
| `updated_at` | 이 task에 반영한 마지막 메시지(`fms/task` 또는 `fms/assignment`)의 시각(FMS 시계) |

**목록 `GET /api/tasks`**

- 순서: `updated_at`이 늦은 것부터(같으면 `task_id` 순).
- `?status=TO_PICKUP`: 그 상태만. 위 상태 코드가 아니면 `400 VALIDATION_ERROR`.
- `?agv_id=AGV-B01`: 그 AGV가 맡은(`agv_id`) task만. 모르는 AGV면 빈 목록.
- 둘 다 주면 둘 다 맞는 것만.
- 끝난 task(`COMPLETED`·`CANCELLED`·`FAILED`)는 **끝난 뒤 30분 동안** 목록과 상세에 남고, 그 뒤 메모리에서 빠진다(decision D-067). 빠질 때 `/topic/tasks`로 따로 알리지 않는다. 화면은 다시 연결하거나 새로 고칠 때 목록에서 없어진다.
- 재시작하면 DB(V5 `fms_task`, `fms_task_assignment`)에서 진행 중인 task 전부와 30분 안에 끝난 task, 마지막 배정을 복구한다. 복구할 때는 `/topic/tasks`로 보내지 않는다. 브로커가 다시 보낸 옛 메시지는 반영되지 않는다(task는 revision, 배정은 msg_id).

**`mappers.js`(`mapTask`)와 비교** (화면은 이번에 고치지 않는다)

이름이 같은 필드는 모두 같은 뜻이다. 다른 점만 적는다.

| 서버 필드 | `mapTask` | 차이 |
| --- | --- | --- |
| `updated_at` | `updatedAt` (`updated_at` 없으면 `ts`) | 서버는 `ts`를 보내지 않는다. 늘 `updated_at`을 읽는다 |
| `plan_id`, `plan_seq`, `spec`, `leg` | 읽지 않음 | 서버만 보냄 |
| `block_cause`, `revision` | 읽지 않음 | 서버만 보냄. 화면이 쓰려면 `mapTask`에 더한다 |
| `assignment` (`agv_id`, `prev_agv_id`, `reason`, `detail`, `assigned_at`) | 읽지 않음 | 배정 이유를 보여 주려면 `mapTask`에 더한다(계약 3.8의 목적) |
| `status` 값 11개 | 화면 `TASK_STATUS_LABEL`에 모두 있음(`PLANNED`, `REQUESTED` 포함) | 차이 없음 |

## 셀 키트 재고 `kit-stock` (T3-64)

셀(S1~S4)에 쌓인 키트 수. 목록 항목 = `/topic/kit-stocks` 메시지(상세 API는 없다). 키는 `(zone_id, kit_code)`이고, S4는 키트마다 한 행이다.
계약은 T3-65 OpenAPI v0.1.1 `KitStock`(`current_lot_no`는 lot 요청이라 아직 보내지 않는다).

```json
{"items":[
  {"zone_id":"S1","kit_code":"KIT-S1","qty":6,"max_qty":8,"reorder_point":3,"inbound_qty":0,"updated_at":"2026-11-18T10:00:00.12+09:00"},
  {"zone_id":"S4","kit_code":"KIT-S1","qty":-1,"max_qty":1,"reorder_point":0,"inbound_qty":0,"updated_at":"2026-11-18T10:21:04.5+09:00"}
],"total":6}
```

| 필드 | 뜻 |
| --- | --- |
| `zone_id`, `kit_code` | 재고 기준 시트의 셀·키트 |
| `qty` | 그 셀·키트의 마지막 `KIT_CONSUMED`·`KIT_SUPPLIED`(계약 §3.3)에 담긴 `stock` **그대로**. 서버는 더하거나 빼지 않는다. **음수도 그대로**(결품 허용 정책). 이벤트를 받기 전에는 재고 기준 `init_stock` |
| `max_qty`, `reorder_point` | 재고 기준 시트 `max_stock`, `reorder_point` |
| `inbound_qty` | 싣고 오는 중인 수량. `to_station`을 스테이션 기준정보의 `zone_id`로 바꾼 뒤, 같은 셀·`kit_code`의 끝나지 않은 `KIT_SUPPLY` 작업 `qty`를 모두 더한다 |
| `updated_at` | 마지막 키트 이벤트의 `ts`. 이벤트를 받기 전에는 초기 적재 시각(서버가 기준정보를 처음 읽은 시각). null이 아니다 |

받는 규칙 (`equip/{equip_id}/event`의 `KIT_*`):

- 셀은 `equip_id`로 기준정보 설비 시트의 `zone_id`를 찾는다. 같은 셀의 여러 설비(예: S4-EQ1·S4-EQ2)에서 온 이벤트는 한 항목으로 합친다.
- `stock`은 필수 정수다. 없으면 `MISSING_FIELD`로 거부한다. 기준정보에 없는 설비·키트, 재고 기준 시트에 없는 셀·키트 조합은 `UNKNOWN_ID`로 거부한다(이력에도 남지 않는다).
- 원본은 설비 이벤트 표 `equip_event_message`(T3-47 V6)다. 키트 재고만의 표는 따로 두지 않는다.
- 같은 `msg_id`는 한 번만 저장하고, 새로 저장된 이벤트만 **커밋된 뒤** 현재값에 반영한다(중복·롤백은 현재값과 발행에 영향 없음).
- 현재값은 `ts`가 가장 늦은 이벤트다. 더 오래된 `ts`는 이력(`recent_equip_events`)에는 남지만 현재값과 발행을 바꾸지 않는다.
  같은 `ts`면 **먼저 저장된 이벤트(행 id가 작은 것)**가 남는다. 커밋 순서와 관계없이 같은 결과가 나온다.
- 초기 적재 시각은 표시용이다. 순서 비교에 쓰지 않으므로 그보다 이른 `ts`의 이벤트도 첫 이벤트로 반영된다.
- 재시작하면 설비별 최근 20개 복구와 **따로**, 설비·키트마다 최신 키트 이벤트(`ts` 내림차순, 같으면 id 오름차순)를 읽어 셀로 합쳐 복원한다. 다른 이벤트가 많이 쌓여도 재고가 빠지지 않는다. 복원 중에는 보내지 않는다.
- 음수 `stock`도 그대로 저장하고 보여 준다. V6에 `stock` CHECK가 없다(D-074, #61). 별도 마이그레이션은 필요 없다.

`inbound_qty` 계산 규칙 (`fms/task`의 `KIT_SUPPLY`, T3-71):

- DB: `fms_task.kit_code`·`qty` 열과 제약은 V8(`V8__add_fms_task_kit_supply.sql`, T3-79)에서 반영됐다. 기존 `KIT_SUPPLY` 행이 있는 DB는 원본 FMS 정보로 보정한 뒤 적용하며, 임의 수량을 채워 넣지 않는다.
- 진행 중 작업은 상태가 `COMPLETED`, `FAILED`, `CANCELLED`가 아닌 `KIT_SUPPLY`다. 같은 셀·키트에 여러 건이면 `qty`를 합한다.
- `KIT_SUPPLY`의 `kit_code`와 `qty`는 필수이며, 등록된 키트 코드와 `qty >= 1`만 받는다.
- 작업의 revision이 실제로 반영됐을 때 해당 셀·키트의 `/topic/kit-stocks`를 다시 보낸다. 완료·실패·취소가 되거나 도착 셀·키트가 바뀌면 이전 항목도 다시 보낸다. 중복 메시지와 낮은 revision은 수량이나 발행을 바꾸지 않는다.
- 키트 공급 작업이 끝나면 그 작업의 수량을 합계에서 제외한다. 같은 셀·키트에 다른 미완료 공급 작업이 없으면 `inbound_qty`는 0이 된다. 실제 `qty`는 뒤이어 받은 설비의 `KIT_SUPPLIED` 이벤트에 담긴 `stock`으로 갱신한다.
- 도착 스테이션이 없거나 기준정보에서 구역을 찾을 수 없는 작업은 셀별 합계에 넣지 않는다.
- `updated_at`은 재고 이벤트 시각이며 작업 시각이 아니다. 공급 작업만 바뀌면 `inbound_qty`와 발행은 바뀌지만 `updated_at`은 유지된다.
