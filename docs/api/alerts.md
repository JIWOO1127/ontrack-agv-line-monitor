# 경보·정지 권고 API와 WebSocket (M9, T3-8)

- 계약: `docs/design/interface.md` §4("정지 권고 규칙", "검사 라인 대기 정지 권고", WebSocket)·§5(권한)·§6(오류). 이 문서는 M9 부분의 상세다.
- 결정 기록: `docs/sdd/T3-8-walking-skeleton/decision.md` D-056 이후
- 권한: 모두 **로그인(OPERATOR 이상)**. 로그인 안 하면 `401 UNAUTHENTICATED`. 확인(POST)은 CSRF 헤더가 필요하다(`docs/api/auth.md`).
- JSON 필드 이름은 snake_case, 시각은 ISO-8601 `+09:00`(`docs/api/tracking.md`와 같은 규칙).
- **목록 항목 = 상세 응답 = 확인 응답 = WebSocket 메시지**, 모두 같은 모양이다. 화면은 `id`로 찾아 덮어쓴다.
- 목록 응답은 `{"items":[...],"total":n}`.

## 경보·권고 한 건 `alert`

정지 권고(`LINE_STOP_RISK`, `INSPECTION_IDLE`)와 기본 경보(나머지)를 **한 모양, 한 목록**으로 다룬다. `type`으로 구분한다.

```json
{
  "id": 12,
  "type": "LINE_STOP_RISK",
  "level": "CRITICAL",
  "status": "OPEN",
  "target": "BF",
  "target_kind": "ZONE",
  "margin_s": -36,
  "margin_state": "NUMBER",
  "calc": {
    "bf_occupied": 2, "bf_capacity": 2, "takt_s": 124,
    "t_next_s": 52, "t_full_s": 52, "t_clear_s": 88, "eta_agv_s": 88, "eta_cell_s": 0,
    "t_bf_full_s": 0,
    "primary_cause": "AGV_SHORTAGE",
    "worst": {
      "margin_s": -40, "primary_cause": "AGV_SHORTAGE",
      "causes": [{"code": "BODY_AGV_SHORTAGE", "message": "쉬는 차체 AGV가 BF에서 멂: AGV-B03 92초 (작업 중 2대)"}],
      "at": "2026-11-16T18:02:30+09:00"
    }
  },
  "causes": [
    {"code": "BODY_AGV_SHORTAGE", "message": "쉬는 차체 AGV가 BF에서 멂: AGV-B03 88초 (작업 중 2대, 통신 끊김 1대)"}
  ],
  "actions": [],
  "opened_at": "2026-11-16T18:02:10+09:00",
  "updated_at": "2026-11-16T18:02:41+09:00",
  "acked_by": null,
  "acked_at": null,
  "cleared_at": null,
  "since_at": null
}
```

| 필드 | 뜻 |
| --- | --- |
| `id` | 번호(정수). 확인 API에 쓴다 |
| `type` | 아래 "종류" 표 |
| `level` | `WARNING` 주의, `CRITICAL` 심각(정지 권고는 "정지 권고, 확인 필요"). 정지 권고가 `UNKNOWN`이면: 새로 열 때 `WARNING`, 이미 열려 있으면 **직전 단계를 그대로 둔다**(`CRITICAL`이면 `CRITICAL` 유지). `margin_state = UNKNOWN`이고 `level = CRITICAL`이면 직전 판정을 유지한 것이다. `UNKNOWN`인 동안은 해제하지 않는다. 경보 확인(ACK)은 이 규칙을 바꾸지 않는다(T3-87 4번) |
| `status` | `OPEN` 열림, `ACKED` 확인함(아직 원인이 남아 있음), `CLEARED` 해제됨 |
| `target` / `target_kind` | 대상 ID와 종류: `ZONE`(zone_id), `EQUIPMENT`(equip_id), `AGV`(agv_id) |
| `margin_s` | 정지 권고만. 여유(초, 정수로 내림) = `t_full_s − t_clear_s`. **`null`이면 무한대로 계산됐다.** 위험한 무한대인지 안전한 무한대인지는 `margin_state`로 본다. 기본 경보는 항상 `null` |
| `margin_state` | 정지 권고만. 기본 경보는 `null`. `NUMBER`: `margin_s`에 값이 있다. `CANNOT_CLEAR`: `t_clear_s`가 무한대(쉬는 차체 AGV 없음, 목적 셀 고장 등). BF를 비울 수 없어 **위험**, `margin_s`는 `null`. `NO_RISK`: `t_full_s`가 무한대(메인 라인에 차가 없음). BF가 찰 일이 없어 **안전**, `margin_s`는 `null`. 둘 다 무한대면 `NO_RISK`. **`UNKNOWN`(T3-87 4번): 판단 불가.** `t_clear_s`가 무한대인데 AGV 쪽에 모르는 것(통신 끊김·받은 적 없음·작업 여부 모름·위치 모름·BF 픽업 담당 ETA 무효)이 섞이거나, 셀 쪽에 모르는 것(결품 셀의 키트 공급 ETA 무효, T3-93)이 섞여 "BF를 비울 수 없음"을 확정할 수 없다. `margin_s`는 `null`. 화면은 **"관리자 확인 필요"**로 보인다. 목적 셀이 모두 못 쓰는 상태면 AGV 쪽을 몰라도 `CANNOT_CLEAR`다(확정 근거가 먼저). 통신 끊김 AGV는 후보로 쓰지 않지만 그 한 대만으로 비움 불가를 확정하지도 않는다. 화면은 `margin_s`가 `null`일 때 이 값으로 문구를 고른다 |
| `calc` | 정지 권고만. 계산에 쓴 값(초). 무한대인 값은 `null`. 기본 경보는 `null`. `t_full_s` = 빈 칸 수 × 택트 + `t_next_s`로, BF가 물리적으로 차는 시점이 아니라 **다음 차체를 받지 못하는(입고 차단) 시점**이다(예: BF 1/2, 다음 유입 52초, 택트 124초 → BF가 차는 것은 52초 뒤, 입고 차단은 176초 뒤이고 `t_full_s`는 176). 화면에 "BF 만차 예상"으로 쓰지 않는다(T3-87). `t_bf_full_s` = BF가 물리적으로 꽉 차는 시점 = 빈 칸이 없으면 0, 있으면 (빈 칸 수 − 1) × 택트 + `t_next_s`(위 예에서 52). 표시용이고 여유·단계 계산에는 쓰지 않는다. 다음 차가 없고 빈 칸이 있으면 `null`(T3-87 3번, 저장하지 않고 응답 때 계산). `eta_agv_s` = BF 픽업 담당 AGV의 슬롯 해제 ETA(`fms/task`의 `pickup_eta_s`), 유효한 담당 AGV가 없으면 가장 가까운 쉬는 차체 AGV의 이동 시간(아래 `BODY_AGV_SHORTAGE`). **`primary_cause`(T3-100)** = 결정 원인 하나(아래 "결정 원인"), `T_clear`가 0이면 `null`. **`worst`(T3-100)** = 이 경보의 가장 위험했던 순간 `{margin_s, primary_cause, causes, at}`. 여유가 더 낮아질 때만 바뀐다. `margin_s`가 `null`이면 비움 불가(가장 낮음). 판단 불가(`UNKNOWN`)·만차 위험 없음은 바꾸지 않는다. 판단 불가로 연 경보는 숫자나 비움 불가가 나올 때까지 `null`. 해제 뒤·재시작 뒤에도 남는다. 원인별 집계(`docs/api/line-margins.md`)가 이 값으로 경보를 묶는다. 둘 다 `calc` jsonb에 저장하며 마이그레이션은 없다(예전 행은 `null`) |
| `causes` | 원인 후보 `{code, message}`. 비어 있을 수 있다 |
| `actions` | 조치 제안 `{code, message}`. 기본 경보는 보통 `[]` |
| `opened_at` / `updated_at` | 처음 열린 시각 / 마지막으로 바뀐 시각(단계·원인·여유·여유 상태가 바뀔 때) |
| `acked_by` / `acked_at` | 확인한 사람의 사번과 시각. 확인 전 `null` |
| `cleared_at` | 해제 시각. 열려 있으면 `null` |
| `since_at` | 상태가 시작된 시각(timestamptz, +09:00). **`AGV_STALLED`만 값이 있다:** AGV가 멈춘 시각(판정 시간을 세기 시작한 시각). 화면은 `지금 − since_at`으로 경과 시간을 보인다. 열린 동안 바뀌지 않는다. 다른 종류는 `null` (T3-75) |

### 종류

| `type` | 대상 | 단계 | 언제 열고 언제 해제 |
| --- | --- | --- | --- |
| `LINE_STOP_RISK` | `BF` (ZONE) | 여유 < 주의 기준 → WARNING, 여유 < 정지 권고 기준 → CRITICAL | 1초마다 계산. 여유 ≥ 해제 기준인 상태가 정해진 시간 이어지면 해제. 기준값은 기준정보 운영 기준 시트 |
| `INSPECTION_IDLE` | `Q-CV1` (EQUIPMENT) | WARNING | **아직 계산하지 않음**(기준값이 11/17에 정해짐). 종류 이름만 있다 |
| `LINE_BLOCKED` | 막힌 구역 (ZONE) | CRITICAL | 라인 상태 `BLOCKED` → 열림, 다른 상태 → 해제. M5·BF가 막히면 그동안 `LINE_STOP_RISK`는 해제된다(권고가 아니라 실제 정지) |
| `EQUIP_FAULT` | 설비 (EQUIPMENT) | CRITICAL | 설비 상태 `FAULT` → 열림, 다른 상태 → 해제 |
| `INV_TRIP` | 인버터 설비 (EQUIPMENT) | CRITICAL | 인버터 설비(지금은 `Q-CV1`)가 `FAULT`면 `EQUIP_FAULT` 대신 이것 |
| `COMM_LOST` | 설비·구역·AGV | WARNING | M8이 통신 끊김으로 판정 → 열림, 다시 받으면 해제. AGV는 끊기기 직전 위치·작업·적재와 현장 확인 안내가 붙는다(아래 "AGV 통신 끊김 원인·조치") |
| `AGV_STALLED` | AGV | WARNING | 작업 중인 AGV가 "AGV 진행 없음 판정 시간"(기본 20초) 동안 서 있음 → 열림, 조건이 하나라도 깨지면 해제(아래 "AGV 진행 없음 원인·조치", T3-75). 1초 판정에서 정지 권고보다 먼저 본다 |

### 결정 원인 `calc.primary_cause` (T3-100)

`T_clear = max(eta_agv_s, eta_cell_s)`를 정한 쪽의 원인 하나. **`eta_cell_s ≥ eta_agv_s`면 셀 쪽**(둘 다 무한대여도), 아니면 AGV 쪽. `T_clear`가 0이면 `null`.
`causes`는 여유를 더 깎은 원인부터 놓고 같으면 셀 쪽을 먼저 두므로, **`causes[0]`은 결정 원인과 같은 쪽**이다(AGV 쪽은 항상 `BODY_AGV_SHORTAGE`).

| 쪽 | 조건 (위에서부터 처음 맞는 것) | `primary_cause` | `causes[0].code` |
| --- | --- | --- | --- |
| 셀 | `eta_cell_s` 무한대이고 목적 셀 중 고장·통신 끊김 설비가 있음 | `CELL_FAULT` | `CELL_FAULT` |
| 셀 | `eta_cell_s` 무한대이고 고장 없음(결품 셀만 못 씀) | `KIT_SHORTAGE` | `KIT_SHORTAGE` |
| 셀 | 유한, 고른 셀이 결품(키트 기다림) | `KIT_SHORTAGE` | `KIT_SHORTAGE` |
| 셀 | 유한, 고른 셀이 작업 중 | `CELL_FULL` | `CELL_FULL` |
| AGV | BF 픽업 담당 AGV가 진행 없음으로 무효, 또는 진행 없음으로 뺀 차체 AGV가 계산에 쓴 AGV보다 BF까지 더 가까움 | `AGV_STALLED` | `BODY_AGV_SHORTAGE` |
| AGV | BF 픽업 담당 AGV가 통신 끊김으로 무효, 또는 통신 끊김으로 뺀 차체 AGV가 계산에 쓴 AGV보다 더 가까움 | `AGV_COMM_LOST` | `BODY_AGV_SHORTAGE` |
| AGV | `eta_agv_s` 무한대이고 모르는 AGV가 섞임(작업 여부·위치 모름, 받은 적 없음, 담당 ETA 값 없음·오래됨·상태 모름) | `UNKNOWN` | `BODY_AGV_SHORTAGE` |
| AGV | 그 밖(오는 AGV가 늦음, 쉬는 AGV가 멂, 모두 작업 중·충전 필요, 멈춘·끊긴 AGV가 있지만 더 멂) | `AGV_SHORTAGE` | `BODY_AGV_SHORTAGE` |

- AGV 쪽은 유한·무한 관계없이 위 순서로 본다(11/21 결정). "더 가까움"은 뺀 AGV의 마지막 노드에서 BF까지 시간(구간 거리표)이 계산에 쓴 AGV의 시간보다 작은 것이다. 계산에 쓴 AGV가 없으면(무한대) 위치를 아는 뺀 AGV는 모두 더 가깝다. 위치를 모르면(스테이션이 아닌 노드) 더 가깝다고 보지 않는다.
- 결정 원인이나 `worst`만 바뀌어도 경보를 다시 저장하고 `/topic/alerts`로 보낸다. `alert_event`는 늘지 않는다(열림·단계 변경·확인·해제만).

### 원인·조치 코드 (정지 권고)

| `causes[].code` | 뜻 |
| --- | --- |
| `CELL_FAULT` | BF 맨 앞 차의 목적 셀(기본·넘침)이 고장 또는 통신 끊김 |
| `CELL_FULL` | 목적 셀에 차가 있어 받을 수 없음(남은 작업 시간) |
| `BODY_AGV_SHORTAGE` | 쉬는 차체 AGV가 없거나 멂(작업 중·진행 없음·충전 필요·통신 끊김 포함). 진행 없음 AGV가 있으면 끝에 ` · 진행 없음: AGV-B04(D_Q1, 18:00:00부터)`. **BF 픽업 담당 AGV가 있으면(T3-87)** 그 AGV가 먼저: 유효하면 `BF 픽업 담당 AGV-B01 40초`(받은 `pickup_eta_s` 그대로, 경과 시간을 빼지 않음). 무효(값 없음·30초 넘은 값·통신 끊김·AGV 상태 모름·진행 없음)면 쉬는 AGV 계산으로 대체하고 앞에 `BF 픽업 담당 AGV-B01 ETA 확인 필요(통신 끊김) · `를 붙인다. 30초는 11/20 임시값 |
| `KIT_SHORTAGE` | 셀 키트 결품(T3-93). 목적 셀에 도착했지만 시작하지 않은 차가 있고 그 셀 키트 재고 ≤ 0. 결품 셀마다 한 줄. 문구: `결품: S2 키트 0개, 공급 중 5개 · AGV-P01 도착 40초`(그 셀 준비 시간 = 40 + 셀 사이클) / `… · 공급 작업 없음`(무한대) / `… · 공급 수량 부족`(공급 qty를 더해도 1개 미만, 무한대) / `… · AGV-P01 도착 확인 필요(값 없음)`(무한대, 모름 → `UNKNOWN`이 될 수 있음). 고른 셀이 결품이면 그 셀의 `CELL_FULL`은 내지 않는다. 키트 이벤트를 못 받은 셀은 결품으로 보지 않는다. 판단 규칙은 `docs/design/interface.md` §4 |

| `actions[].code` | 뜻 |
| --- | --- |
| `PRIORITIZE_IDLE_AGV` | 유휴 차체 AGV를 BF에 우선 배정. **더 이상 내지 않는다**(T3-88): 어떤 AGV를 BF로 보낼지는 FMS가 정한다. 예전 경보 이력에는 남아 있을 수 있다. 정지 권고의 AGV 쪽 조치는 진행 없음 AGV가 있을 때 그 `AGV_STALLED`의 조치(`FIELD_CHECK`·`OBSTACLE_CHECK`·`CALL_FMS`)뿐이고, AGV 부족은 원인 `BODY_AGV_SHORTAGE`로 보인다 |
| `USE_S4` | S4(유연 셀) 대체 투입. **기본 셀(S2 등)이 고장이거나 차가 있고, S4가 비어 있고 고장이 아닐 때만** 낸다(T3-87). 기본 셀이 비었으면 내지 않는다. S4로 가는 중인 운반(예약)은 아직 보지 않는다 |
| `ACTION_UNAVAILABLE` | 권할 조치를 지금 실행할 수 없음과 그 이유(T3-87). 문구: `S4 대체 투입 불가: S4 작업 중, 남은 40초`(사이클이 끝났어도 차가 남아 있으면 작업 중, 남은 0초) / `S4 대체 투입 불가: S4 고장(S4-EQ2 FAULT)` / `S4 대체 투입 불가: S4 키트 결품`(S4의 차가 키트를 기다림, T3-93). `AGV 우선 배정 불가: 쉬는 차체 AGV 없음`은 T3-88부터 내지 않는다 |

### AGV 진행 없음 원인·조치 (T3-75)

**열리는 조건(모두):** 통신 정상 + 서 있음(`driving=false`) + 남은 노드를 앎 + `order_id`로 찾은 FMS 작업이 이 AGV에 배정돼 있고 상태가 `ASSIGNED`·`TO_PICKUP`·`TO_DROPOFF`. 이 상태(규칙·작업·작업 상태가 같음)가 판정 시간 동안 이어지면 연다.

| 규칙 | 추가 조건 | 예 (11/18 시연) |
| --- | --- | --- |
| ① 작업 상태 불일치 | 남은 노드 0 | AGV는 주문을 끝내고 섰는데 FMS는 `TO_PICKUP` |
| ② 경로 중간 정지 | 남은 노드 1 이상 (위치는 보지 않음) | BF로 가다가 일시 정지 |

- 열리지 않음: `LOADING`·`UNLOADING`(서 있는 게 정상), 끝난 작업 뒤 대기, 작업 없음(충전 등), 남은 노드 모름, 작업이 다른 AGV에 배정됨.
- 해제: 주행 재개, 작업 상태 바뀜, 작업 끝남, 남은 노드가 바뀌어 규칙이 바뀜, 통신 끊김(그때부터는 `COMM_LOST`가 맡는다). 바뀐 조건으로 다시 판정 시간을 센다.
- 재시작 직후 차체 AGV state를 기다리는 동안은 판정하지 않는다(정지 권고와 같다).
- 판정 시간: 운영 기준 "AGV 진행 없음 판정 시간". 행이 없으면 기본 20초(서버 로그에 한 번 남김). 근거: 11/18 측정에서 정상 정차는 최대 6.3초, 멈춤은 588초 이상(계산값).

| | `code` | `message` 예 |
| --- | --- | --- |
| `causes` 1줄 | `AGV_STALLED` | `AGV-B04 진행 없음: 위치 D_Q1, 작업 T-000123(TO_PICKUP), 18:00:00부터 정지` (위치를 모르면 `위치 모름`) |
| `actions` 1줄 (위에서부터 먼저 맞는 것) | `FIELD_CHECK` | `AGV-B04 현장 확인(D_Q1)` — AGV `errors`가 있거나 배터리 ≤ 충전 진입 기준 |
| | `OBSTACLE_CHECK` | `AGV-B04 주변 장애물 확인` — 규칙 ② |
| | `CALL_FMS` | `FMS 담당 호출: AGV-B04 작업 상태 불일치` — 규칙 ① |

- 멈춘 시각은 `since_at` 필드로 준다(예: `"since_at": "2026-11-18T18:00:00+09:00"`, 그래서 `opened_at`은 대개 판정 시간 20초 뒤). 문구의 시각(KST `HH:mm:ss`)도 같은 값이다. 문구에 매초 바뀌는 "n초째"를 쓰지 않아서, 같은 상태면 다시 저장·전송하지 않는다. 경과 시간은 화면이 `since_at`으로 계산한다.
- `COMM_LOST`와 달리 열린 동안 조치가 바뀔 수 있다(예: 오류가 생기면 `FIELD_CHECK`로 갱신, `updated_at`이 바뀜).

### AGV 통신 끊김 원인·조치 (T3-61)

AGV `COMM_LOST`는 응답 모양을 바꾸지 않고 `causes`·`actions` 줄로 상황을 알려준다. **모두 통신이 끊기기 직전에 서버가 가진 정보다.** 설비·구역 `COMM_LOST`는 그대로(`causes` 1줄 "… 신호 없음", `actions` 빈 목록).

- `causes`는 항상 아래 순서로 4줄이다. 3번째 줄의 `code`로 운반 중인지 구분한다.

| 순서 | `causes[].code` | `message` 예 | 뜻 |
| --- | --- | --- | --- |
| 1 | `COMM_LOST` | `AGV-B01 신호 없음 · 서버 마지막 수신 18:00:01` | **서버가 그 AGV의 state를 마지막으로 받은 시각**(AGV 응답 `last_received_at`, KST `HH:mm:ss`). AGV가 보낸 시각(`last_ts`)이나 경보 시각(`opened_at`)이 아니다. 받은 기록이 없으면 `기록 없음` |
| 2 | `AGV_LAST_NODE` | `끊기기 직전 위치: 노드 N-BF-OUT` | 마지막 확인 노드(`last_node_id`). 노드가 없고 좌표만 있으면 `노드 모름 (좌표 x=30.0 y=38.8)`, 둘 다 없으면 `모름` |
| 3 | `AGV_TRANSFER` | `끊기기 직전 작업: 운반 중 T-000123 · 단계 TO_DROPOFF · 남은 노드 2 · 작업 차체 PV5-261116-0003` | 운반 중이던 작업: FMS `task_id`, 단계(`status`), 남은 노드, 작업 차체(task `body_no`, 모르면 `모름`) |
| 3 | `AGV_NO_TRANSFER` | `끊기기 직전 작업: 운반 중 아님 (마지막 작업 T-000123 COMPLETED)` | 운반 중이 아니었다. 주문 없음, 또는 남은 `order_id`의 작업이 끝남 |
| 3 | `AGV_TASK_UNKNOWN` | `끊기기 직전 작업: 확인 불가 (주문 T-000999의 FMS 작업 정보 없음 · 남은 노드 모름)` | 운반 중인지 판단할 수 없다(아래 표). **운반 중으로 보지 않는다** |
| 4 | `AGV_LOAD` | `끊기기 직전 적재(AGV 보고): 차체 PV5-261116-0003` | AGV state `loads`(AGV가 싣고 있다고 보고한 것). 없으면 `없음`. `BODY` → 차체, `KIT` → 키트 |

- **작업 차체와 적재는 뜻이 다르다.** "작업 차체"는 FMS task가 운반하기로 한 차(`TO_PICKUP`이면 아직 싣기 전), "적재(AGV 보고)"는 AGV가 실제로 싣고 있다고 보고한 것이다. 둘을 합치지 않고 각각 쓴다.
- **운반 중 판단.** `order_id`는 작업을 끝내도 AGV state에 남는다(VDA 5050). 그래서 `order_id`로 FMS task를 찾고 남은 노드(`remaining_nodes`)와 함께 본다.

| AGV `order_id` | FMS task(`task_id` = `order_id`) | `remaining_nodes` | 3번째 줄 |
| --- | --- | --- | --- |
| 없음 | — | — | `AGV_NO_TRANSFER` (AGV가 받은 주문 없음) |
| 있음 | 끝남(`COMPLETED`·`CANCELLED`·`FAILED`) | 아무 값 | `AGV_NO_TRANSFER` (마지막 작업 끝남) |
| 있음 | 없음(받은 적 없음, 끝난 뒤 보관 시간이 지나 빠짐) | `0` | `AGV_NO_TRANSFER` (노드를 모두 지남) |
| 있음 | 없음 | `null` 또는 1 이상 | `AGV_TASK_UNKNOWN` (FMS 작업 정보 없음) |
| 있음 | 진행 중이지만 다른 AGV에 배정 | 아무 값 | `AGV_TASK_UNKNOWN` (다른 AGV에 배정됨) |
| 있음 | 진행 중 | `null` 또는 `0` | `AGV_TASK_UNKNOWN` (진행 여부 확인 불가: 남은 노드 모름 / 노드를 모두 지남. 내리는 중일 수 있다) |
| 있음 | 진행 중, 이 AGV에 배정 | 1 이상 | `AGV_TRANSFER` |

- `actions`는 1줄, `code`는 `FIELD_CHECK`(현장 확인 필요). 위치·작업에 따라 문구가 바뀐다.
  - 운반 중: `현장 확인 필요: AGV-B01을(를) 노드 N-BF-OUT 부근에서 확인 · 작업 T-000123 운반 상태와 차체 적재 확인`
  - 위치·작업 모름: `현장 확인 필요: AGV-B01 마지막 위치 모름 · 현장에서 AGV를 찾아 확인 · 운반 작업 진행 여부 확인`
  - 운반 중 아님: `현장 확인 필요: AGV-B01을(를) 노드 D_S2 부근에서 확인` (적재 보고가 있으면 ` · 적재물 확인`)
- **원인·조치는 경보를 열 때 한 번 만든다.** 열려 있는 동안(확인했어도) 끊김 판정이 다시 와도 바꾸지 않고 보내지 않는다. 끊긴 뒤 FMS가 task를 바꿔도(재배정·취소) "직전" 문구를 덮어쓰지 않는다. 지금 task 상태는 `GET /api/tasks/{task_id}`로 본다. 정상 state를 다시 받으면 해제된다(`CLEARED`).
- 문구는 쉼표(`,`)를 쓰지 않고 ` · `로 나눈다(화면이 줄을 쉼표로 이어 붙여도 읽히게).

```json
{
  "id": 31,
  "type": "COMM_LOST",
  "level": "WARNING",
  "status": "OPEN",
  "target": "AGV-B01",
  "target_kind": "AGV",
  "margin_s": null,
  "margin_state": null,
  "calc": null,
  "causes": [
    {"code": "COMM_LOST", "message": "AGV-B01 신호 없음 · 서버 마지막 수신 18:00:01"},
    {"code": "AGV_LAST_NODE", "message": "끊기기 직전 위치: 노드 N-BF-OUT"},
    {"code": "AGV_TRANSFER", "message": "끊기기 직전 작업: 운반 중 T-000123 · 단계 TO_DROPOFF · 남은 노드 2 · 작업 차체 PV5-261116-0003"},
    {"code": "AGV_LOAD", "message": "끊기기 직전 적재(AGV 보고): 차체 PV5-261116-0003"}
  ],
  "actions": [
    {"code": "FIELD_CHECK", "message": "현장 확인 필요: AGV-B01을(를) 노드 N-BF-OUT 부근에서 확인 · 작업 T-000123 운반 상태와 차체 적재 확인"}
  ],
  "opened_at": "2026-11-16T18:00:06+09:00",
  "updated_at": "2026-11-16T18:00:06+09:00",
  "acked_by": null,
  "acked_at": null,
  "cleared_at": null,
  "since_at": null
}
```

- 같은 종류·같은 대상은 **열린 것이 하나뿐**이다. 단계·원인·여유가 바뀌면 새로 만들지 않고 그 한 건을 갱신한다(`updated_at`이 바뀜).
- 확인한(`ACKED`) 권고가 WARNING에서 CRITICAL로 올라가면 다시 `OPEN`이 되고 `acked_by`·`acked_at`이 비워진다(다시 확인 필요). 확인 기록은 서버 이력에 남는다.

## 엔드포인트

| 메서드 | 경로 | 성공 | 오류 |
| --- | --- | --- | --- |
| GET | `/api/recommendations` | 200 목록. 열린 것(`OPEN`·`ACKED`) 전부 + 최근 해제 50건, `updated_at` 최신순 | |
| GET | `/api/recommendations?status=OPEN` | 200 그 상태만(`OPEN`, `ACKED`, `CLEARED`). `CLEARED`는 최근 100건 | 다른 값이면 400 `VALIDATION_ERROR` |
| GET | `/api/recommendations/{id}` | 200 한 건 | 없으면 404 `NOT_FOUND` |
| POST | `/api/recommendations/{id}/acknowledgements` | 200 확인한 뒤의 한 건(`status: ACKED`, `acked_by`, `acked_at`). 본문 없음 | 없으면 404, **이미 확인했거나 해제됐으면 409 `CONFLICT`** |
| POST | `/api/recommendations/{id}/briefings` | 200 경보 음성 안내 문구 | 잘못된 언어·미지원 경보는 400, 없으면 404 |
| GET | `/api/recommendations/{id}/briefings/audio?language=ja` | 200 `audio/wav` | 잘못된 언어·미지원 경보는 400, 없으면 404. 합성 엔진을 사용할 수 없으면 204 |

```json
{"status":409,"code":"CONFLICT","message":"이미 확인한 경보입니다.","errors":[],"ts":"2026-11-16T18:03:00+09:00"}
```

- URL 이름은 계약 그대로 `recommendations`지만, 기본 경보도 같은 목록에 나온다(`type`으로 구분).

## 경보 음성 안내 (T3-70)

로그인 세션이 필요하며 문구 조회 POST에는 CSRF 토큰을 사용한다. 요청 본문 예시는 `{"language":"vi"}`다. 문구와 WAV는 `ko`, `en`, `ja`, `zh-CN`, `vi`를 지원하고, 그 밖의 언어는 400 `VALIDATION_ERROR`다. 이 호출은 경보 상태를 바꾸지 않는다.

| 대상 경보 | 안내 내용 |
| --- | --- |
| `LINE_STOP_RISK` | 단계, 메인 라인 정지 권고와 대상, 남은 여유(초) 또는 BF를 비울 수 없음, BF·차체 AGV 확인 후 작업자 HMI에서 판단. **`margin_state = UNKNOWN`이면(T3-87 4번)** "정지 권고"·"정지 여부 판단"을 말하지 않는다: 단계, 메인 라인 정지 위험 확인 필요와 대상, (`level = CRITICAL`이면) 직전 판정 유지, 현재 자료로 판단할 수 없음·관리자 확인 필요, BF·차체 AGV의 상태와 통신 확인. 예: "주의. 메인 라인 정지 위험 확인이 필요합니다. 대상 BF. 현재 자료로 판단할 수 없습니다. 관리자 확인이 필요합니다. BF와 차체 AGV의 상태와 통신을 확인하세요." |
| `INSPECTION_IDLE` | 단계, 검사 라인 대기 권고와 대상, 곧 올 차 없음, 검사 컨베이어 정지 여부 확인 |
| `LINE_BLOCKED` | 단계, 라인 막힘과 대상, 현장 확인 |
| `EQUIP_FAULT` / `INV_TRIP` | 단계, 설비 고장 / 인버터 트립과 대상, 설비(인버터·컨베이어) 확인 |
| `COMM_LOST` (`EQUIPMENT` / `ZONE`) | 단계, 설비 통신 끊김 / 라인 신호 끊김과 대상, 연결 확인 |
| `COMM_LOST` (`AGV`) | 단계, 통신 끊김, 마지막 확인 노드, 서버 마지막 수신 시각, 운반 작업, 현장 확인 |

```json
{"text":"Warning. Communication with AGV-01 was lost. The last known node was N-01. An on-site check is required. Check the AGV and its load.","source":"template"}
```

- 단계는 `WARNING` → 주의(Warning, 注意, 警告, Cảnh báo), `CRITICAL` → 위험(Critical, 重大, 严重, Nghiêm trọng)이다.
- **문구는 언어별 검수한 템플릿으로 만든다.** DB의 원인·조치 원문(`message`)은 읽지 않는다. AGV 통신 끊김만 원인 줄에서 노드·시각·작업 ID를 정해진 형식(영문·숫자·`_.-`)일 때 꺼내 쓴다.
- 대상 ID가 정해진 형식(영문·숫자·`_.-`, 40자 이하)이 아니면 ID 대신 "대상"(the target, 対象, 对象, đối tượng)이라고 읽는다. 외부 값이 음성 명령처럼 읽히지 않게 하기 위해서다.
- Ollama는 AGV 통신 끊김의 첫 문장만 바꿀 수 있다. 응답이 언어별 허용 문장과 같을 때만 쓰고 `source`는 `ollama`다. Ollama 접속 실패, 시간 초과, 응답 형식 불일치, 동시 생성 중에는 같은 뜻의 템플릿을 쓰고 `source`는 `template`이다. 다른 경보는 항상 `template`이다.
- WAV는 내장 eSpeak NG로 만든다(음성: `ko`, `en-us`, `cmn`, `vi`). 문구 1,000자 이하, 실행 3초 이내, 동시 2개까지다. 실행 파일 없음, 비정상 종료, 시간 초과, 소리 없는 WAV, 동시 실행 초과면 **204**(본문 없음)다.
- **일본어(`ja`) 음성은 만들지 않는다(204).** eSpeak NG 1.52.0 `ja` 음성은 가나만 읽고 한자를 글자마다 영어 "Chinese letter"로 읽는다(11/19 백엔드 이미지에서 `espeak-ng -v ja -q --ipa`와 WAV로 확인). 경보 안내 일본어 문구는 대부분 한자라 알아들을 수 없다. 일본어 화면은 안내 문구(POST)만 보이고 자동 낭독 버튼을 끈다. 일본어 낭독이 필요하면 일본어 전용 음성 엔진을 별도 이슈로 검토한다.
- 실패는 서버 로그(WARN)에 종류별로 남긴다: Ollama 연결 실패·시간 초과·잘못된 응답(HTTP 상태, 내용 없음, JSON 아님, 허용 형식 불일치), 음성 합성 실행 파일 없음·비정상 종료·시간 초과·WAV 생성 실패·동시 실행 제한. 프롬프트, 안내 문구, 경보 원문은 기록하지 않는다.

로컬 Ollama를 사용할 때 `ollama pull qwen3:4b`로 모델을 준비하고 백엔드에 `ONTRACK_ALERT_OLLAMA_URL=http://127.0.0.1:11434`을 설정한다. 백엔드가 컨테이너 안에서 실행되면 해당 컨테이너에서 접근 가능한 Ollama 주소를 사용한다. 모델을 바꾸려면 `ONTRACK_ALERT_OLLAMA_MODEL`을 지정한다. URL 기본값은 빈 문자열이며 이 경우 템플릿만 사용한다.

### 관제 화면의 경보음·자동 낭독

- 상단 **경보음**을 켜면 새로 열린 `OPEN` WARNING·CRITICAL과 WARNING에서 CRITICAL로 올라간 경보에 소리를 낸다. `ACKED`, `CLEARED`, 같은 단계로 다시 온 실시간 메시지에는 소리를 내지 않는다.
- **자동 낭독**을 켜면 같은 조건의 위 표 경보를 화면 언어로 읽는다. 안내는 FIFO 큐에 넣고 한 안내가 끝난 뒤 다음을 재생한다. 같은 경보 ID·같은 단계는 한 번만 넣고, CRITICAL 격상은 다시 넣는다. 재생 전에 해제(`CLEARED`)되거나 확인(`ACKED`)된 경보는 건너뛴다. 한 안내가 실패해도 다음 안내를 재생하고, 화면에는 번역된 짧은 오류만 보인다.
- 자동 낭독을 끄거나 화면 언어를 바꾸면 진행 중 요청·재생과 대기 큐를 모두 취소한다.
- 두 설정은 앱 세션 동안 유지된다(관제 → 이력·계획·관리 → 관제). AudioContext와 실시간 경보 구독은 앱에 하나다. 브라우저에 저장하지 않으므로 새로고침·새 브라우저 세션은 음소거로 시작하고, 처음 켤 때는 클릭이 필요하다. 로그아웃하면 음소거로 돌아간다.
- 경보 패널과 경보 이력의 원인·조치는 `code`별로 화면 언어로 바꾸고, 식별자·노드·작업·차체 번호·시각·숫자는 원문 그대로 둔다. 모양을 알 수 없는 문구(운영자 입력, 설비 알람 코드, 라인 정지 사유)는 원문으로 보인다. 화면에 표시하는 언어는 [관제 화면 번역 API](ui-translations.md)를 사용한다.

## WebSocket `/topic/alerts`

- 연결 방법은 `docs/api/tracking.md`와 같다(`/ws`, 로그인 세션, 같은 출처).
- 경보·권고가 열리거나, 단계·원인·여유가 바뀌거나, 확인·해제될 때 그 한 건을 보낸다. 모양은 위 `alert`.
- **서버 재시작 직후:** 차체 AGV마다 실시간 state를 한 번 받을 때까지(최대 운영 기준 "통신 끊김 판정 시간" 5초) 정지 권고는 판정하지 않는다. 새로 열지도, 바꾸지도 않는다. 기본 경보는 그대로 나온다(T3-8 decision D-065).
- 정지 권고는 1초마다 다시 계산하지만, **여유(초)·여유 상태(`margin_state`)·단계·원인·상태가 바뀔 때만** 보낸다. 남은 초가 `null` 그대로여도 `CANNOT_CLEAR` → `NO_RISK`로 바뀌면 보낸다.
- 서버를 다시 켤 때 DB에서 복구한 경보는 보내지 않는다. 화면은 다시 연결되면 REST로 목록을 다시 받는다.
