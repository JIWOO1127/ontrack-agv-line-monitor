# OpenAPI 요청서 (T3-65)

FE 화면에 있는데 서버에 아직 없거나 모양이 확정되지 않은 API를 OpenAPI 3.0으로 정리한 **요청서**다.
구현된 API 전체 문서가 아니다. 구현된 API의 원본은 `docs/api/*.md`(tracking.md, alerts.md, auth.md …)다.

| 파일 | 내용 |
| --- | --- |
| [ontrack-fe-requests.yaml](ontrack-fe-requests.yaml) | 요청·합의 대상 HTTP API + 파일 끝 `x-mqtt-requests`(MQTT 계약 변경 요청) |

## 상태 표시 (`x-status`)

| 값 | 뜻 |
| --- | --- |
| `requested` | FE가 요청함. 백엔드 검토 전 |
| `agreed` | 합의함. 구현 전 (담당 이슈는 `x-owner`) |
| `implemented` | 서버에 구현됨 → 다음 버전에서 이 파일에서 뺀다 |
| `fe-todo` | 서버는 있음. FE 연결만 남음 |

`x-owner` = 담당·Jira 이슈, `x-fe-code` = 응답을 받는 FE 코드(필드 이름이 바뀌면 여기만 고친다).

## 담당별 요청 (0.1.4)

SwaggerHub 왼쪽 목록도 담당자 태그로 묶었다. 같은 표가 YAML `info.description`에 있다.

| 담당 | 할 일 |
| --- | --- |
| 서지우 (PM·기준정보·수집/경보 서버) | 설비 상세 (T3-47) · 설비 이벤트 기간 조회 · 경보 기간 조회 · 권고 확인 응답 확인 · 기준정보 버전 목록, 행 추가·수정 · 감사 로그 action 추가 · **PM: lot 계약 합의, `charging` 포함 여부 결정, 미정 항목 배정** |
| 조성원 (키트 재고·부품 lot) | 키트 재고 API·토픽 (T3-64, **#72 머지됨**) · lot 저장 · 차량 `steps[].kit_lots` · 설비 이벤트 `lot_no` · 키트 재고 `current_lot_no` · `GET /api/kit-lots/{lot_no}` |
| 최승재 (생산 시뮬레이터) | `KIT_SUPPLIED`·`KIT_CONSUMED`에 `lot_no` (공급 1회 = lot 1개, FIFO) |
| 정예림 (FMS) | KIT_SUPPLY task `load_id` = lot_no · AGV 배정·재배정 사건 |
| 성재원 (FE) | 감사 로그 화면 연결 · 키트 lot 화면 |
| 미정 (PM 배정) | AGV `charging` (결정 대기) · 차량 목록 기간·상태·페이지 쿼리 · AGV 이벤트 기간 조회(백엔드) |

## 11/18 요약

| 상태 | 항목 |
| --- | --- |
| implemented (11/18 머지) | 셀 키트 재고 `GET /api/kit-stocks`·`/topic/kit-stocks` (T3-64 조성원 #72, `inbound_qty`는 T3-45 전까지 0) · 설비 `values`·`recent_equip_events` (T3-47 #61) — 다음 버전에서 뺀다 |
| requested | AGV `charging` — T3-64 포함 여부 PM 결정 대기 (FE는 그전까지 위치로 추정)
| requested | 키트 lot: 차량 `steps[].kit_lots`, 설비 이벤트 `lot_no`, `GET /api/kit-lots/{lot_no}`(역추적) |
| requested | 이력 기간 조회: 경보 `GET /api/alerts/history`, 차량 `GET /api/vehicles?from&to…`, 설비 이벤트 `GET /api/equipment-events`, AGV 이벤트 `GET /api/agv-events` |
| requested | 기준정보 `GET /api/master-data/versions`, 행 `POST`·`PATCH` (master-data-admin.md 초안 중 남은 것) |
| implemented (11/18 확인) | 권고 확인 응답 = 200 + 경보 한 건 — 다음 버전에서 뺀다 |
| fe-todo | 감사 로그 `GET /api/audit-logs` (+ 계획 발행·사용자 변경 action 추가 요청) |
| MQTT | `KIT_SUPPLIED`·`KIT_CONSUMED`에 `lot_no`, FMS KIT_SUPPLY `load_id` = lot — **interface.md 변경이라 PM 합의 필요** |

요청하지 않은 것: 계획 진행률(`released`·`done`) — PM이 이번 통합에서 뺌(plans.md).

### 키트 lot 규칙 (제안)
- lot = **키팅대에서 한 번 보낸 묶음**(`KIT_SUPPLIED` 1번 = lot 1개, `qty`개 키트가 같은 lot)
- 번호 `{kit_code}-{YYMMDD}-{seq3}` (예: `KIT-S2-261118-007`), 처음 재고는 `-000`
- 셀에서는 먼저 들어온 lot부터 쓴다(FIFO). `KIT_CONSUMED`의 `lot_no` → 그 차의 셀 공정 1회차 `kit_lots`
- 범위 밖: 키트 lot ↔ 부품 lot 대응(창고 시스템 몫)

## SwaggerHub에 올리기

원본은 이 저장소 파일이다. SwaggerHub(조직 `student-fe3-e57`)는 보여 주고 댓글 받는 곳이다.

1. **처음:** SwaggerHub › Create New › Import and Document API › 이 YAML 파일 선택
   - 이름 `OnTrack-FE-Requests`, 버전은 `info.version`(지금 `0.1.4`)
   - **Visibility는 Private으로** (팀 내부 문서). 서버 주소·계정·사번은 넣지 않는다
2. **바뀌면:** 이 파일을 PR로 고치고 `info.version`을 올린 뒤, SwaggerHub에서 새 버전으로 붙여 넣는다
3. SwaggerHub 댓글로 합의한 내용은 이 파일에 반영(PR)하고 `x-status`를 바꾼다

## 검사

```bash
npx --yes @redocly/cli@1.34.3 lint docs/api/openapi/ontrack-fe-requests.yaml
```
의존성에는 넣지 않는다(npx로 한 번 실행). 11/18 결과: 오류 0, 경고 1(`info.license.url` 없음 — 내부 문서라 둠).
