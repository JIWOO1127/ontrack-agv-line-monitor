# 정지 위험 여유시간 이력과 원인별 집계 API (T3-100)

정지 위험(`LINE_STOP_RISK`)의 여유가 어떻게 움직였는지(그래프), 어떤 원인이 많았는지(집계)를 본다.
여유·결정 원인·`worst`의 뜻은 `docs/api/alerts.md`("결정 원인", `calc`). 표는 `V10__create_line_margin_sample.sql`.

- 권한: 로그인(OPERATOR 이상). GET이라 CSRF 헤더는 필요 없다.
- 시각 파라미터: ISO-8601 **오프셋 포함**(`2026-11-21T09:00:00+09:00`, `Z`도 됨). URL에서는 `+`를 `%2B`로 쓴다.
  기간은 `from` 포함, `to` 제외. 응답 시각은 모두 `+09:00`.
- 오류: `from`·`to`가 없거나, 형식이 틀리거나(오프셋 없음 포함), `from ≥ to`이거나, 기간 상한을 넘으면
  `400 VALIDATION_ERROR`(공통 오류 형식, `message`에 이유).

## 여유시간 이력 `GET /api/line-margins?from=&to=`

기간 상한 **24시간**(최대 17,280행). `at` 오름차순. 목록 형식 `{"items":[...],"total":n}`.

```json
{
  "items": [
    {"at": "2026-11-21T10:00:00+09:00", "margin_s": 56, "margin_state": "NUMBER", "level": "WARNING",
     "primary_cause": "CELL_FULL", "t_full_s": 176, "t_clear_s": 120, "eta_agv_s": 18, "eta_cell_s": 120,
     "bf_occupied": 1},
    {"at": "2026-11-21T10:00:05+09:00", "margin_s": null, "margin_state": "CANNOT_CLEAR", "level": "CRITICAL",
     "primary_cause": "AGV_SHORTAGE", "t_full_s": 52, "t_clear_s": null, "eta_agv_s": null, "eta_cell_s": 0,
     "bf_occupied": 2}
  ],
  "total": 2
}
```

| 필드 | 뜻 |
| --- | --- |
| `at` | 5초 칸의 시작 시각(…:00, :05, :10 …). **실제 계산 시각과 최대 1초(판정 주기) 차이가 난다**: 그 칸의 첫 1초 판정 값을 남긴다 |
| `margin_s` | 여유(초, 내림). `margin_state`가 `NUMBER`가 아니면 `null` |
| `margin_state` | `NUMBER`, `CANNOT_CLEAR`(비움 불가, 위험), `NO_RISK`(만차 위험 없음, 안전), `UNKNOWN`(판단 불가) |
| `level` | 그 순간 열린 정지 위험 경보의 단계(`WARNING`, `CRITICAL`). 열린 경보가 없으면 `null` |
| `primary_cause` | 결정 원인. `T_clear`가 0이면 `null` |
| `t_full_s`, `t_clear_s`, `eta_agv_s`, `eta_cell_s` | 계산 값(초, 반올림). 무한대는 `null` |
| `bf_occupied` | BF 점유 칸 수 |

- 저장: 1초 판정 중 5초 칸이 바뀔 때 1행. 저장은 별도 스레드가 하므로 DB가 느려도 판정을 막지 않는다.
  대기열(720건 = 1시간)이 차면 그 행은 버리고 경고 로그를 남긴다.
- 빈칸: 계산할 수 없는 순간(BF 상태 모름·통신 끊김), 재시작 직후 차체 AGV state를 기다리는 동안, 앱이 꺼져 있던 동안은 행이 없다.
  그래프는 빈칸을 선으로 잇지 않는다(권장).
- 같은 칸이 두 번 와도(재시작 등) 1행이다(처음 값). 오래된 행 삭제(보관 기간)는 아직 없다.

## 정지 위험 원인별 집계 `GET /api/line-stop-causes?from=&to=`

기간 상한 **31일**. `opened_at`이 기간 안인 정지 위험 경보를 `calc.worst.primary_cause`로 묶는다.

```json
{
  "from": "2026-11-21T00:00:00+09:00",
  "to": "2026-11-22T00:00:00+09:00",
  "stop_risk": [
    {"primary_cause": "CELL_FAULT", "count": 2, "total_duration_s": 400, "min_margin_s": null, "min_margin_state": "CANNOT_CLEAR"},
    {"primary_cause": "AGV_STALLED", "count": 1, "total_duration_s": 50, "min_margin_s": -1, "min_margin_state": "NUMBER"}
  ],
  "warning_only": [
    {"primary_cause": "AGV_SHORTAGE", "count": 2, "total_duration_s": 60, "min_margin_s": 0, "min_margin_state": "NUMBER"}
  ]
}
```

| 필드 | 뜻 |
| --- | --- |
| `stop_risk` | 정지 위험에 닿은 경보: `worst.margin_s < 0` 또는 비움 불가(`worst.margin_s = null`) |
| `warning_only` | 주의만 있었던 경보: `worst.margin_s ≥ 0`, 또는 `worst`가 없음 |
| `primary_cause` | `worst.primary_cause`. `worst`가 없으면(판단 불가만 있었던 경보, T3-100 전 행) `UNKNOWN` |
| `count` | 경보 수 |
| `total_duration_s` | 경보가 열려 있던 시간의 합(초) = (`cleared_at`, 열려 있으면 지금) − `opened_at`. **기간 경계로 자르지 않는다** |
| `min_margin_s` | 묶인 경보들의 `worst.margin_s` 중 가장 낮은 값. `null`이면 `min_margin_state`로 구분 |
| `min_margin_state` | `NUMBER`, `CANNOT_CLEAR`(비움 불가가 하나라도 있음 = 가장 낮음), `UNKNOWN`(묶인 경보 모두 `worst` 없음) |

- 정렬: `count` 내림차순, 같으면 `primary_cause` 이름순. 경보가 없으면 두 목록 모두 `[]`.
- "정지 위험"은 경보 단계(`CRITICAL`)가 아니라 여유 < 0 기준이다(11/21 결정). 단계 기준값은 운영 기준 시트에서 바뀔 수 있다.
