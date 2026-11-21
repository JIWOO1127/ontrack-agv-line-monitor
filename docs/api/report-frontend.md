# 운영 보고서 — 프론트 요청서 (T3-72) — 초안

화면 `/report`(T3-72)는 지금 있는 조회 API만 써서 브라우저에서 집계한다. 종류는 쿼리 `?type=`(`ops` 기본·`bottleneck`·`daily`·`shift`·`quality`)이고 종류마다 필요한 원천만 부른다. **요청 A(기간 집계)는 아직 없음(requested)**, 담당·일정은 PM이 정한다. **요청 B(AI 해석)는 T3-74에서 구현함(implemented)** — §3.

## 1. 지금 화면이 쓰는 것과 한계

기본 종류 **관제 근무 정리**(`ops`)는 관제 요원이 기간 동안 일어난 일과 대응을 되돌아본다. 생산 실적 보고서가 아니다(생산 쪽은 §1-1의 새 종류).
구성: 요약(지표 5칸 + 수치 근거) → 경보·정지 권고(시간대별, 반복 경보 상위, 확인·해제까지 시간, 30분 넘게 열린 경보) → 설비(고장 정지 상위, 통신 끊김) → 차량 흐름(리드타임 분포·IQR 이상치, 공정별 머문 시간·재작업) → AI 해석 → 데이터 출처와 한계(접힘).

| 원천 | API | 한계 (출처) |
| --- | --- | --- |
| 경보 | `GET /api/recommendations` | 열린 것 + **최근 해제 50건**(alerts.md). 더 긴 기간은 잘린다 |
| 설비 | `GET /api/equipments` `recent_events` | 설비마다 **최근 20개**. 고장 구간 = FAULT 기록 ~ 다음 기록 |
| 차량 | `GET /api/vehicles` | 받은 차량 전부. 리드타임 = `registered_at`~`completed_at`, 공정 머문 시간 = `arrived_at`(없으면 `started_at`)~`ended_at` |
| AGV 운송·재배정 | `GET /api/tasks` | 끝난 task는 **30분**만 보관 → 근무 정리에는 넣지 않고, 교대 인수인계의 **지금 값**(진행 중·막힌 작업)에만 쓴다. 재배정 이력은 조회 API 없음 |

값이 없으면 `집계 없음`, 건수가 5 미만이면 분위수·이상치를 계산하지 않는다(`표본 부족`). 목업·시드 값으로 채우지 않는다.

## 1-1. 보고서 종류별 원천과 계산 (새 API 없음)

기본 규칙은 같다: 건수 5 미만 `표본 부족`, 못 세면 `집계 없음`, 차체 번호가 중복돼도 한 번만 센다, 시각은 KST·기간은 시작 포함·끝 제외, 7일 초과 기간은 거절한다.

| 종류 | 원천 | 계산 | 한계·정한 기준 |
| --- | --- | --- | --- |
| 공정 병목 `bottleneck` | `GET /api/vehicles`, 기준정보(`zones.cycle_sec`, `settings` BF 칸 수) | 대기 = `arrived_at`→`started_at`, 작업 = `started_at`→`ended_at`. 재작업 회차(`round`≥2)는 `arrived_at`이 null이라 대기에서 빠진다. 대기열 = 도착했고 아직 시작하지 않은 차량 수의 시간대별 최댓값. 부하율 = 처리 횟수 × `cycle_sec` ÷ 기간 길이 | 부하율 '주의'는 85% 이상(11/21 확정). BF는 작업 시간이 없어 **칸 점유율**(칸 수 기준)로 따로 계산한다(11/21 확정). `cycle_sec`가 숫자가 아닌 공정(S4)은 뺀다 |
| 일일 실적 `daily` | `GET /api/vehicles`, `GET /api/plans`, 기준정보(사양 이름) | 완료 = `completed_at`이 기간 안, 투입 = `registered_at`이 기간 안. 계획 총량 = 기간 안 `released_at`인 RELEASED 계획의 `total` 합 | **사양·시간대별 계획 수량 API가 없어 계획선은 총량 ÷ 기간 길이**(일정하게 편 값). 계획 행 조회 API가 생기면 교체 |
| 교대 인수인계 `shift` | 차량, 경보, `GET /api/tasks`, `GET /api/kit-stocks`, `GET /api/agvs`, `GET /api/equipments`, 기준정보 | **지금 값**: 라인 안 차량(구역별), 열린 경보, 설비 상태, AGV 배터리(기준정보 `battery_low_pct`), 키트 재고(재주문점 이하 = 임박), 막힌 작업. 기간은 '이번 교대 완료'와 고장·정지 합계에만 쓴다 | 교대 구간은 주간 08~16·야간 16~24(11/21 확정). '대기 많음' = 한 구역 2대 이상(11/21 확정). 메모·인수 확인은 **서버에 저장하지 않고** 화면과 내려받는 문서·PDF에만 들어간다 |
| 공정 품질 `quality` | `GET /api/vehicles`, 기준정보(NG 사유·사양 이름) | 판정 = `result`가 OK/NG인 회차(종료 시각이 기간 안). 1차 합격 = 재작업 0번인 완료 차량. NG 사유 순서 = 같은 차량의 `round` 순 `ng_code` | 불량의 물리적 원인은 데이터에 없다. 판정 20건 미만 공정의 NG율은 연하게 표시. 구상에 있던 '사양 선택' 칸은 이번에 뺐다(사양×사유 표가 대신 보여 준다) |

AI 해석은 종류마다 요약 모양이 다르다(`domain/reports/*.js`의 `*ForAi`, `summary.report`에 종류 이름). 어느 종류든 차체 번호·사번·설비/AGV ID는 넣지 않는다. 백엔드는 바꾸지 않았다.

### 1-2. 내려받기: 문서(.docx)와 PDF (T3-99, Markdown 내려받기를 대신함)
- **문서(.docx):** 결재 문서(기안문) 모양의 Word 파일. 위쪽에 문서 정보(문서번호 `OT-날짜-시각-종류코드`, 기안일자, 기안부서 `관제팀`, 기안자=로그인한 사람의 이름)와 결재란(기안·검토·승인, 기안 칸에 이름과 날짜를 미리 적고 검토·승인은 비워 서명하게 함), 그 아래 제목 줄(`<보고서 제목> 보고 (<조회 기간>)`), 번호 붙은 본문(1. 개요, 2. …, 하위는 가. 나.), 표(머리 줄은 쪽을 넘어가도 반복), 맺음말 `위와 같이 보고합니다.`와 `끝.`, 머리글(문서번호)·바닥글(쪽 번호) 순서다. 본문 글은 화면과 같은 글(`domain/reports/markdown.js`)을 `domain/reports/docBlocks.js`가 블록(절·글머리표·표·문단·인용)으로 나눠 `views/report/docxExport.js`가 그린다(그래서 화면과 어긋나지 않는다). `docx` 라이브러리는 버튼을 누를 때만 불러온다. 기안부서는 로그인 정보에 부서가 없어서 `docxExport.js`의 `DOC_DEPARTMENT` 고정값이다. 글꼴은 맑은 고딕(없는 PC는 Word가 대체). 파일 이름은 `ontrack-<종류>-YYYYMMDD-HHmm.docx`(생성 시각, KST).
- **PDF:** 'PDF 내려받기'를 누르면 바로 파일이 내려간다(인쇄창 없음). 화면의 머리·본문을 화면 밖에서 폭 1100px 한 장의 그림으로 찍어(`html2canvas`) A4 쪽으로 잘라 묶는다(`jspdf`). 쪽은 카드 중간에서 되도록 자르지 않는다(`domain/reports/pdfPages.js`). 버튼·AI 해석을 만들지 않은 칸은 빼고, 접힌 "데이터 출처와 한계"는 펴서 담고, 입력한 메모·체크는 옮긴다. 두 라이브러리는 버튼을 누를 때만 불러온다(`views/report/pdfExport.js`). 한계: 글자가 그림이라 **선택·검색이 안 된다**. 아주 긴 보고서는 캔버스 높이 한계(16000px) 때문에 해상도를 낮춘다. 인쇄(Ctrl+P)는 `report.css`의 `@media print`로 따로 정돈돼 있다.
- 교대 메모·인수 확인은 서버에 저장하지 않고 두 파일에만 들어간다.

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
- 권한: 로그인한 모든 역할. 400 `VALIDATION_ERROR`(summary 없음·빔, 12,000자 초과, 차체 번호·8자리 사번 포함, `summary.report`가 모르는 값)

- 본문: `{"summary": {...}}` — 화면 `domain/report.js` `reportForAi()`가 만든 집계 요약(기간, 영역별 status·수치·이름표, 조회 시점 값, 데이터 한계). **차체 번호·사번·설비 ID·원시 로그는 넣지 않는다.**
- 서버 규칙: 로컬 모델만(이름이 `:cloud`로 끝나면 거부, 다른 모델로 바꾸지 않음), 시간 제한. 응답의 `<think>` 블록만 뺀다.
- **보고서 종류별 지시 (T3-99):** 요약의 `report` 값(`ops`·`bottleneck`·`daily`·`shift`·`quality`)으로 서버가 그 보고서의 목적에 맞는 지시문을 고른다(`report/service/ReportInterpretationProfile`). 값이 없으면 `ops`(관제 근무 정리), 모르는 값이면 모델에 보내지 않고 400(`errors[0].field = summary.report`). 종류마다 목적, 이 보고서에서 볼 것, 확인 항목의 기준, JSON 키의 한국어 용어 풀이, 응답 제목이 다르다.

  | report | 목적 | 해석 제목 / 확인 항목 제목 |
  | --- | --- | --- |
  | `ops` 관제 근무 정리 | 한 근무의 경보·설비 고장·차량 흐름을 정리해 운영 상태를 되짚는다 | 운영상 의미 / 다음 확인 항목 |
  | `bottleneck` 공정 병목 | 어느 공정 앞에서 기다렸는지, 대기가 부하율 높은 공정과 겹치는지로 병목 후보를 좁힌다 | 병목 해석 / 추가로 확인할 항목 |
  | `daily` 일일 실적 | 계획 대비 완료, 시간대별 편차, 재작업의 영향을 평가한다 | 실적 평가 / 추가로 확인할 항목 |
  | `shift` 교대 인수인계 | 다음 근무조가 위험한 순서(경보→설비→AGV→키트→작업)로 확인할 지금 상태를 인계한다 | 인계 요점 / 다음 조가 먼저 확인할 항목 |
  | `quality` 공정 품질 | NG가 몰린 공정·사유·시간대를 좁히고 1차 합격률·재작업 부담을 본다 | 품질 해석 / 추가로 확인할 항목 |

  표본 기준처럼 화면이 정한 값은 요약에 실어 보내고(`bottleneck.min_sample`·`load_warn_pct`, `quality.min_judged`) 서버 지시가 그 키를 부른다(기준을 한 곳에서만 정한다).
- 공통 규칙: 근거로 받은 수치만 쓰고, 원인·인과는 가설로만 쓴다. 새 수치를 만들지 않고 계산해서 새 값을 만들지도 않는다. 표본 부족·집계 없음·조회 실패 영역은 판단하지 않는다. 데이터 한계(`limits`)를 밝힌다. 제목은 서버가 붙인다(모델이 따라 써도 한 번만 남긴다).
- 응답 200: `{ "model": "qwen3:4b", "text": "…", "generated_at": "…", "unverified_numbers": ["4.2"] }`
  - 서버는 Ollama에 JSON 모양 `{"meaning", "checks"}`을 요구(structured output)하고, 모델 문장을 고치지 않고 위 표의 종류별 제목(기본 `운영상 의미:` / `다음 확인 항목:`) 아래로 엮어 `text`로 준다. qwen3는 `think: false`만으로는 생각 과정을 본문에 써서(11/18 확인) 형식을 강제한다.
  - `unverified_numbers`: 문장에 있지만 보낸 요약에 없는 숫자(값이 같으면 같은 숫자). 화면·문서·PDF에 '요약에 없는 숫자 — 확인 필요'로 보인다.
- 재시도(T3-99): 모델이 내는 일시적 불량(빈 문장, JSON 형식 오류, **지시문의 틀 문구를 해석 대신 그대로 돌려준 응답**)은 서버가 최대 3번까지 다시 부른다. 연결 실패·시간 초과·설정 문제는 다시 불러도 같아서(시간 초과를 두 번 기다리게 하지 않으려고) 바로 실패로 알린다. 베낀 안내문은 AI 문장으로 내보내지 않는다.
- 실패: 503 `AI_UNAVAILABLE`(연결 실패·시간 초과·빈 응답·세 번 모두 불량). 화면은 오류를 알리고 집계 보고서·내려받기는 그대로 쓴다.
- **응답 지침 문구는 실제 요약으로 검증한 것이다(11/21).** qwen3:4b는 예시 JSON·자리표시자·"베끼지 말라"는 말·지침 문장에 절을 하나 더하는 것만으로도 지시문을 그대로 베껴 쓴다(실제 요약 8번 중 7번). 바꾸려면 `tools/dev-ai`로 화면에서 종류마다 여러 번 돌려 본다.
- 화면 표시: "AI 해석 (검토용 초안)" + 모델 이름 + 생성 시각. 고정 문장이나 신호 ID 선택 결과를 AI 문장으로 표시하지 않는다.
- **가짜 모드에서 보기(개발·발표용, T3-99):** 가짜 모드에는 AI 서버가 없어 503이다. 개발 서버에서 `VITE_AI_URL`을 주면 가짜 모드에서도 그 주소의 '개발용 AI 연결 서버'(실제 해석 서비스를 DB·로그인 없이 로컬에서만 연다)로 요청한다. 배포 빌드·서버 모드에서는 쓰지 않는다. 사용법은 `tools/dev-ai/README.md`.

## 4. 화면 쪽 바꿀 곳 (요청 A가 생기면)

- `frontend/src/api/report.js`: 원천 조회 대신 요청 A 하나를 부르고, `domain/report.js`는 응답 매핑만 한다.
