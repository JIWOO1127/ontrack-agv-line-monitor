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

**메시지를 아직 못 받은 설비·구역·AGV**도 목록에 나온다(3D 화면이 기준정보 전체를 그려야 해서, 11/16 결정).
이때 ID 말고는 모두 `null`(설비·구역 `state: null`, AGV `comm_lost: null`), 목록 필드는 `[]`이다.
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
| `/topic/equipments` | 설비 1대 | 상태 메시지를 반영할 때(1초 재전송 포함), 통신 끊김 판정 때 |
| `/topic/zones` | 구역 1개 | 라인 상태를 반영할 때, 통신 끊김 판정 때 |
| `/topic/vehicles` | 차량 1대 | 차량 이벤트를 반영할 때 |
| `/topic/agvs` | AGV 1대 | AGV state를 반영할 때. **AGV마다 초당 2번까지**, 그 사이 값은 마지막 것만 |
| `/topic/tasks` | (FMS 작업 때) | 아직 보내지 않음 |
| `/topic/alerts` | (M9 정지 권고 때) | 아직 보내지 않음 |

- 서버를 다시 켤 때(복구)는 보내지 않는다. 다시 연결하면 REST로 목록을 다시 받는다.
- 같은 값이 다시 올 수 있다(1초 재전송). 화면은 바뀐 것만 다시 그린다(AGENTS.md §8).

## 설비 `equipment`

```json
{
  "equip_id": "S2-EQ1",
  "state": "FAULT",
  "current_body_no": "PV5-261116-0002",
  "alarm_code": "E-102",
  "state_since": "2026-11-16T10:15:31.2+09:00",
  "last_ts": "2026-11-16T10:15:31.12+09:00",
  "last_received_at": "2026-11-16T10:15:31.2+09:00",
  "utilization": 0.75,
  "recent_events": [
    {"from": null, "to": "RUN", "at": "2026-11-16T10:00:00+09:00", "alarm_code": null},
    {"from": "RUN", "to": "FAULT", "at": "2026-11-16T10:15:31.12+09:00", "alarm_code": "E-102"}
  ]
}
```

| 필드 | 뜻 |
| --- | --- |
| `state` | `RUN` 가동, `IDLE` 대기, `STOP` 정지, `FAULT` 고장, `COMM_LOST` 통신 끊김(5초), `null` 받은 적 없음 |
| `current_body_no` | 지금 설비에 있는 차체. 없으면 `null` |
| `alarm_code` | 고장 코드. 고장이 아니면 `null` |
| `state_since` | 지금 상태가 시작된 시각(서버 기준) |
| `last_ts` / `last_received_at` | 마지막 메시지에 적힌 시각 / 서버가 받은 시각 |
| `utilization` | 가동률 0~1 = RUN ÷ (RUN+IDLE+STOP+FAULT), 서버가 켜진 뒤 누적(decision D-024). 모르면 `null` |
| `recent_events` | 상태가 바뀐 기록, 오래된 것부터 최근 20개. `from`이 `null`이면 처음 받은 상태 |

받은 적 없는 설비: `{"equip_id":"CHA-EQ1","state":null,"current_body_no":null,"alarm_code":null,"state_since":null,"last_ts":null,"last_received_at":null,"utilization":null,"recent_events":[]}`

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
