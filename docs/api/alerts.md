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
    "t_next_s": 52, "t_full_s": 52, "t_clear_s": 88, "eta_agv_s": 88, "eta_cell_s": 0
  },
  "causes": [
    {"code": "BODY_AGV_SHORTAGE", "message": "쉬는 차체 AGV가 BF에서 멂: AGV-B03 88초 (작업 중 2대, 통신 끊김 1대)"}
  ],
  "actions": [
    {"code": "PRIORITIZE_IDLE_AGV", "message": "유휴 차체 AGV를 BF에 우선 배정"}
  ],
  "opened_at": "2026-11-16T18:02:10+09:00",
  "updated_at": "2026-11-16T18:02:41+09:00",
  "acked_by": null,
  "acked_at": null,
  "cleared_at": null
}
```

| 필드 | 뜻 |
| --- | --- |
| `id` | 번호(정수). 확인 API에 쓴다 |
| `type` | 아래 "종류" 표 |
| `level` | `WARNING` 주의, `CRITICAL` 심각(정지 권고는 "정지 권고, 확인 필요") |
| `status` | `OPEN` 열림, `ACKED` 확인함(아직 원인이 남아 있음), `CLEARED` 해제됨 |
| `target` / `target_kind` | 대상 ID와 종류: `ZONE`(zone_id), `EQUIPMENT`(equip_id), `AGV`(agv_id) |
| `margin_s` | 정지 권고만. 여유(초, 정수로 내림) = `t_full_s − t_clear_s`. **`null`이면 무한대로 계산됐다.** 위험한 무한대인지 안전한 무한대인지는 `margin_state`로 본다. 기본 경보는 항상 `null` |
| `margin_state` | 정지 권고만. 기본 경보는 `null`. `NUMBER`: `margin_s`에 값이 있다. `CANNOT_CLEAR`: `t_clear_s`가 무한대(쉬는 차체 AGV 없음, 목적 셀 고장 등). BF를 비울 수 없어 **위험**, `margin_s`는 `null`. `NO_RISK`: `t_full_s`가 무한대(메인 라인에 차가 없음). BF가 찰 일이 없어 **안전**, `margin_s`는 `null`. 둘 다 무한대면 `NO_RISK`. 화면은 `margin_s`가 `null`일 때 이 값으로 문구를 고른다 |
| `calc` | 정지 권고만. 계산에 쓴 값(초). 무한대인 값은 `null`. 기본 경보는 `null` |
| `causes` | 원인 후보 `{code, message}`. 비어 있을 수 있다 |
| `actions` | 조치 제안 `{code, message}`. 기본 경보는 보통 `[]` |
| `opened_at` / `updated_at` | 처음 열린 시각 / 마지막으로 바뀐 시각(단계·원인·여유·여유 상태가 바뀔 때) |
| `acked_by` / `acked_at` | 확인한 사람의 사번과 시각. 확인 전 `null` |
| `cleared_at` | 해제 시각. 열려 있으면 `null` |

### 종류

| `type` | 대상 | 단계 | 언제 열고 언제 해제 |
| --- | --- | --- | --- |
| `LINE_STOP_RISK` | `BF` (ZONE) | 여유 < 주의 기준 → WARNING, 여유 < 정지 권고 기준 → CRITICAL | 1초마다 계산. 여유 ≥ 해제 기준인 상태가 정해진 시간 이어지면 해제. 기준값은 기준정보 운영 기준 시트 |
| `INSPECTION_IDLE` | `Q-CV1` (EQUIPMENT) | WARNING | **아직 계산하지 않음**(기준값이 11/17에 정해짐). 종류 이름만 있다 |
| `LINE_BLOCKED` | 막힌 구역 (ZONE) | CRITICAL | 라인 상태 `BLOCKED` → 열림, 다른 상태 → 해제. M5·BF가 막히면 그동안 `LINE_STOP_RISK`는 해제된다(권고가 아니라 실제 정지) |
| `EQUIP_FAULT` | 설비 (EQUIPMENT) | CRITICAL | 설비 상태 `FAULT` → 열림, 다른 상태 → 해제 |
| `INV_TRIP` | 인버터 설비 (EQUIPMENT) | CRITICAL | 인버터 설비(지금은 `Q-CV1`)가 `FAULT`면 `EQUIP_FAULT` 대신 이것 |
| `COMM_LOST` | 설비·구역·AGV | WARNING | M8이 통신 끊김으로 판정 → 열림, 다시 받으면 해제 |

### 원인·조치 코드 (정지 권고)

| `causes[].code` | 뜻 |
| --- | --- |
| `CELL_FAULT` | BF 맨 앞 차의 목적 셀(기본·넘침)이 고장 또는 통신 끊김 |
| `CELL_FULL` | 목적 셀에 차가 있어 받을 수 없음(남은 작업 시간) |
| `BODY_AGV_SHORTAGE` | 쉬는 차체 AGV가 없거나 멂(작업 중·충전 필요·통신 끊김 포함) |
| `KIT_SHORTAGE` | 셀 키트 결품. **키트 데이터가 없어 지금은 나오지 않는다** |

| `actions[].code` | 뜻 |
| --- | --- |
| `PRIORITIZE_IDLE_AGV` | 유휴 차체 AGV를 BF에 우선 배정 |
| `USE_S4` | S4(유연 셀) 대체 투입 |

- 같은 종류·같은 대상은 **열린 것이 하나뿐**이다. 단계·원인·여유가 바뀌면 새로 만들지 않고 그 한 건을 갱신한다(`updated_at`이 바뀜).
- 확인한(`ACKED`) 권고가 WARNING에서 CRITICAL로 올라가면 다시 `OPEN`이 되고 `acked_by`·`acked_at`이 비워진다(다시 확인 필요). 확인 기록은 서버 이력에 남는다.

## 엔드포인트

| 메서드 | 경로 | 성공 | 오류 |
| --- | --- | --- | --- |
| GET | `/api/recommendations` | 200 목록. 열린 것(`OPEN`·`ACKED`) 전부 + 최근 해제 50건, `updated_at` 최신순 | |
| GET | `/api/recommendations?status=OPEN` | 200 그 상태만(`OPEN`, `ACKED`, `CLEARED`). `CLEARED`는 최근 100건 | 다른 값이면 400 `VALIDATION_ERROR` |
| GET | `/api/recommendations/{id}` | 200 한 건 | 없으면 404 `NOT_FOUND` |
| POST | `/api/recommendations/{id}/acknowledgements` | 200 확인한 뒤의 한 건(`status: ACKED`, `acked_by`, `acked_at`). 본문 없음 | 없으면 404, **이미 확인했거나 해제됐으면 409 `CONFLICT`** |

```json
{"status":409,"code":"CONFLICT","message":"이미 확인한 경보입니다.","errors":[],"ts":"2026-11-16T18:03:00+09:00"}
```

- URL 이름은 계약 그대로 `recommendations`지만, 기본 경보도 같은 목록에 나온다(`type`으로 구분).

## WebSocket `/topic/alerts`

- 연결 방법은 `docs/api/tracking.md`와 같다(`/ws`, 로그인 세션, 같은 출처).
- 경보·권고가 열리거나, 단계·원인·여유가 바뀌거나, 확인·해제될 때 그 한 건을 보낸다. 모양은 위 `alert`.
- **서버 재시작 직후:** 차체 AGV마다 실시간 state를 한 번 받을 때까지(최대 운영 기준 "통신 끊김 판정 시간" 5초) 정지 권고는 판정하지 않는다. 새로 열지도, 바꾸지도 않는다. 기본 경보는 그대로 나온다(T3-8 decision D-065).
- 정지 권고는 1초마다 다시 계산하지만, **여유(초)·여유 상태(`margin_state`)·단계·원인·상태가 바뀔 때만** 보낸다. 남은 초가 `null` 그대로여도 `CANNOT_CLEAR` → `NO_RISK`로 바뀌면 보낸다.
- 서버를 다시 켤 때 DB에서 복구한 경보는 보내지 않는다. 화면은 다시 연결되면 REST로 목록을 다시 받는다.
