# 운영 보고서 — 프론트 요청서 (T3-72) — 초안

화면 `/report`(T3-72)는 지금 있는 조회 API만 써서 브라우저에서 집계한다. **요청 A(기간 집계)는 아직 없음(requested)**, 담당·일정은 PM이 정한다. **요청 B(AI 해석)는 T3-74에서 구현함(implemented)** — §3.

## 1. 지금 화면이 쓰는 것과 한계

화면은 **관제 근무 정리**(관제 요원이 기간 동안 일어난 일과 대응을 되돌아봄)다. 생산 실적 보고서가 아니다.
구성: 요약(지표 5칸 + 수치 근거) → 경보·정지 권고(시간대별, 반복 경보 상위, 확인·해제까지 시간, 30분 넘게 열린 경보) → 설비(고장 정지 상위, 통신 끊김) → 차량 흐름(리드타임 분포·IQR 이상치, 공정별 머문 시간·재작업) → AI 해석 → 데이터 출처와 한계(접힘).

| 원천 | API | 한계 (출처) |
| --- | --- | --- |
| 경보 | `GET /api/recommendations` | 열린 것 + **최근 해제 50건**(alerts.md). 더 긴 기간은 잘린다 |
| 설비 | `GET /api/equipments` `recent_events` | 설비마다 **최근 20개**. 고장 구간 = FAULT 기록 ~ 다음 기록 |
| 차량 | `GET /api/vehicles` | 받은 차량 전부. 리드타임 = `registered_at`~`completed_at`, 공정 머문 시간 = `arrived_at`(없으면 `started_at`)~`ended_at` |
| AGV 운송·재배정 | 없음 | 조회 API 없음, task는 끝난 뒤 **30분**만 보관 → 넣지 않음 |

값이 없으면 `집계 없음`, 건수가 5 미만이면 분위수·이상치를 계산하지 않는다(`표본 부족`). 목업·시드 값으로 채우지 않는다.

## 2. 요청 A — 기간 집계 `GET /api/reports/operations`

원시 이벤트를 브라우저로 내려보내지 않고 서버(DB)에서 집계한다.

- 쿼리: `from`, `to` — ISO 8601, 시간대 포함(예 `2026-11-18T09:00:00+09:00`). **둘 다 필수**, `[from, to)`, `to - from` ≤ 7일. 틀리면 400 `VALIDATION_ERROR`(`errors[].field`).
- 시간대별 칸은 KST 정시. 응답 `tz: "Asia/Seoul"`.
- 권한: 이력 조회와 같게(로그인한 모든 역할).

```json
{
  "from": "2026-11-18T09:00:00+09:00",
  "to": "2026-11-18T17:00:00+09:00",
  "tz": "Asia/Seoul",
  "generated_at": "2026-11-18T17:00:02+09:00",
  "data_latest_at": "2026-11-18T16:59:40+09:00",
  "counts": { "vehicles": 120, "tasks": 260, "alerts": 14, "equip_events": 88, "agv_events": 41 },
  "production": { "completed": 118, "hourly": [{ "hour": "2026-11-18T09:00:00+09:00", "completed": 14 }] },
  "mix": { "by_spec": { "CARGO": 60 }, "by_cell": { "S1": 30 } },
  "tasks": {
    "by_status": { "COMPLETED": 250, "FAILED": 3, "CANCELLED": 7 },
    "by_type": { "BODY_TRANSFER": 236, "KIT_SUPPLY": 24 },
    "lead_time_s": { "n": 250, "p50": 142, "p90": 210 },
    "on_time": { "n": 250, "met": 241 }
  },
  "alerts": { "by_level": { "CRITICAL": 2 }, "by_kind": { "EQUIP_FAULT": 3 }, "ack_s": { "n": 12, "p50": 35 } },
  "equip_events": { "by_type": { "FAULT": 3 }, "hourly": [{ "hour": "…", "count": 11 }] },
  "agv_events": { "by_type": { "REASSIGN_AGV_LOST": 2 }, "hourly": [{ "hour": "…", "count": 5 }] }
}
```

- 값을 셀 수 없는 칸은 `null`(예: 기한이 없으면 `on_time: null`). 0과 구분한다.
- 필요한 저장: task 요청·완료 시각(`fms_task`에 있으면 그대로), task 기한(없으면 `on_time: null`), AGV 이벤트 기록, 설비 이벤트 전체 기록, 해제 경보 전체 기록.

## 3. 요청 B — AI 해석 `POST /api/reports/interpretations` (구현됨, T3-74)

Ollama는 **서버에서** 부른다(`report/service/OllamaReportInterpreter`). 브라우저·Vite 프록시로 부르지 않는다. 배포에서는 T3-70(#90) Compose 내부 네트워크의 Ollama 주소를 준다.

- 설정: `ONTRACK_REPORT_OLLAMA_URL`(없으면 T3-70의 `ONTRACK_ALERT_OLLAMA_URL`, 둘 다 비면 503), `ONTRACK_REPORT_OLLAMA_MODEL`(없으면 `ONTRACK_ALERT_OLLAMA_MODEL`, 기본 `qwen3:4b`), `ONTRACK_REPORT_OLLAMA_TIMEOUT_SECONDS`(기본 90). 요청에 `think: false`(생각 모델이 출력 길이를 다 쓰지 않게)
- 권한: 로그인한 모든 역할. 400 `VALIDATION_ERROR`(summary 없음·빔, 12,000자 초과, 차체 번호·8자리 사번 포함)

- 본문: `{"summary": {...}}` — 화면 `domain/report.js` `reportForAi()`가 만든 집계 요약(기간, 영역별 status·수치·이름표, 조회 시점 값, 데이터 한계). **차체 번호·사번·설비 ID·원시 로그는 넣지 않는다.**
- 서버 규칙: 로컬 모델만(이름이 `:cloud`로 끝나면 거부, 다른 모델로 바꾸지 않음), 시간 제한. 응답의 `<think>` 블록만 뺀다.
- 프롬프트 규칙: 근거로 받은 수치만 쓰고, 운영상 의미와 다음에 확인할 기록을 쓰되 원인·인과는 가설로만 쓴다. 새 수치를 만들지 않는다.
- 응답 200: `{ "model": "qwen3:4b", "text": "…", "generated_at": "…", "unverified_numbers": ["4.2"] }`
  - 서버는 Ollama에 JSON 모양 `{"meaning", "checks"}`을 요구(structured output)하고, 모델 문장을 고치지 않고 `운영상 의미:` / `다음 확인 항목:` 제목 아래로 엮어 `text`로 준다. qwen3는 `think: false`만으로는 생각 과정을 본문에 써서(11/18 확인) 형식을 강제한다.
  - `unverified_numbers`: 문장에 있지만 보낸 요약에 없는 숫자(값이 같으면 같은 숫자). 화면·Markdown에 '요약에 없는 숫자 — 확인 필요'로 보인다.
- 실패: 503 `AI_UNAVAILABLE`(연결 실패·시간 초과·빈 응답). 화면은 오류를 알리고 집계 보고서·내려받기는 그대로 쓴다.
- 화면 표시: "AI 해석 (검토용 초안)" + 모델 이름 + 생성 시각. 고정 문장이나 신호 ID 선택 결과를 AI 문장으로 표시하지 않는다.

## 4. 화면 쪽 바꿀 곳 (요청 A가 생기면)

- `frontend/src/api/report.js`: 원천 조회 대신 요청 A 하나를 부르고, `domain/report.js`는 응답 매핑만 한다.
