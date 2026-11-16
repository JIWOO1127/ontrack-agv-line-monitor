# 투입 계획 업로드·발행 API (S01·M10) — 초안

- 상태: **투입 계획 API 구현, V4 스키마는 Flyway로 반영(PM 승인 11/16)**. 아래 제안 표시는 구현에서 채택한 동작 중 팀 확인이 필요한 항목이다.
- 계약 원본: `docs/design/interface.md` §3.6(`plan/released`)·§4(REST·검증 규칙)·§5(권한)·§6(오류). 이 문서는 그 상세다.
- 화면: 화면 설계서 §5 투입 계획(`/plans`), 프론트 PR #20(`frontend/src/api/plans.js`, `mappers.js`).
- 작업: Jira T3-11, Confluence 「투입 계획 업로드·발행」(PM 진행 순서).
- 공통: JSON 필드는 snake_case, 시각은 ISO-8601 `+09:00`. 변경 요청은 CSRF 헤더가 필요하다(`docs/api/auth.md` CSRF).

각 항목의 근거를 아래 표시로 구분한다.

| 표시 | 뜻 |
| --- | --- |
| **[계약]** | `interface.md`·화면 설계서에 적혀 있다 |
| **[PM]** | PM이 정했다 (Confluence 「투입 계획 업로드·발행」, 17시 30분 통합 지시) |
| **[제안]** | 아직 정하지 않았다. 이 문서의 권장안이고 팀 확인이 필요하다 |
| **[확인 필요]** | 다른 담당자에게 물어야 한다 |

## 1. 엔드포인트

권한은 셋 다 **OPERATOR 이상**(ADMIN 포함)이다 **[계약 §5, PM]**. 로그인하지 않으면 `401 UNAUTHENTICATED`, CSRF 토큰이 없으면 `403 FORBIDDEN`이다.

| 메서드 | 경로 | 요청 | 성공 | 실패 |
| --- | --- | --- | --- | --- |
| POST | `/api/plans` | `multipart/form-data`, 파일 필드 이름 `file` **[PM]** | 새 계획 `201` **[제안]**, 같은 파일 다시 올림 `200` + `duplicate: true` **[제안]** | `400 PLAN_INVALID` **[계약]**, `file` 필드 없음 `400 VALIDATION_ERROR` **[제안]**, 같은 `plan_id`인데 파일이 다름 `409 CONFLICT` **[제안]** |
| GET | `/api/plans` | 없음 | `200 {items, total}` **[계약 §4 목록 형식]** | |
| POST | `/api/plans/{plan_id}/releases` | 본문 없음 | `200` + 계획 1건 **[제안]** | 이미 발행함 `409 CONFLICT` **[PM·계약 §6]**, 없는 계획 `404 NOT_FOUND` **[계약 §6]**, MQTT 발행 실패 `503` **[제안]** |

- **진행률은 이번 통합에서 뺀다 [PM].** `GET /api/plans`는 `released`(투입 대수)와 `done`(완료 대수)를 보내지 않는다. 화면 설계서 §5의 "계획별 상태와 진행률" 중 진행률은 나중에 한다.
- 계획 표(V4)가 없는 DB에서는 저장·목록·발행 요청에 `501 NOT_IMPLEMENTED`를 반환한다(조건은 §5.1). 업로드 데이터가 유효하지 않으면 저장소를 조회하기 전에 `400 PLAN_INVALID`를 반환한다.

## 2. CSV 형식과 검증

- **인코딩:** UTF-8이고, 앞의 BOM은 허용한다 **[제안]**. 엑셀에서는 "CSV UTF-8"로 저장한다. 엑셀 기본 CSV(CP949)는 `row: null`, "UTF-8로 저장해 주세요"로 거부한다.
- **열 이름:** `plan_id, seq, spec, qty, planned_start, priority, note` **[계약 §4]**.
  - 빠진 열, 양식에 없는 열, 같은 열 두 번은 거부한다 **[계약: "열 이름이 다른 파일은 거부"]**.
  - 열 순서는 보지 않는다 **[제안]**.
- **한 파일 = 계획 하나(`plan_id` 하나) [제안].** 계약에는 없는 규칙이다. 기준정보 투입 계획 시트와 프론트 가짜 구현이 이렇게 되어 있다.
- **빈 줄:** 모든 칸이 빈 줄은 건너뛴다. 행 번호는 그대로 센다 **[제안]**.
- **전체 검사:** 틀린 행을 모두 돌려준다. 하나라도 틀리면 아무것도 저장하지 않는다 **[계약 §4, PM]**.

| 열 | 필수 | 타입·형식 | 규칙 | 근거 |
| --- | --- | --- | --- | --- |
| `plan_id` | 예 | 문자열 | 파일 안의 모든 행이 같은 값이어야 한다. URL 경로에 들어가므로 영문·숫자·`-`·`_`만, 40자 이하 | 필수는 계약, 나머지는 **[제안]** |
| `seq` | 예 | 정수 ≥ 1 | **파일(계획) 안에서** 겹치지 않는다. 다른 계획·다른 버전과는 비교하지 않는다. 연속일 필요 없다 | "겹치지 않음"은 계약, 범위는 **[제안]** |
| `spec` | 예 | 문자열 | 기준정보 사양 시트의 `spec_code`에 있어야 한다. 대소문자를 구분한다 | **[계약, PM]** |
| `qty` | 예 | 정수 ≥ 1 | 상한은 없다 | **[계약]** |
| `planned_start` | 아니오 | 실제로 존재하는 `HH:mm:ss` 시각 또는 빈 값 | 발행할 때 최초 업로드 날짜(KST)를 붙인다. 비면 JSON `null`. 아래 2.1 참고 | **[계약 §4]** |
| `priority` | 예 | `보통`·`긴급` | 빈 값과 다른 값은 행 오류. MQTT에는 각각 숫자 `0`·`1`. 아래 2.2 참고 | **[계약 §4]** |
| `note` | 아니오 | 문자열 | 저장만 한다. 발행 메시지에는 넣지 않는다 | **[제안]** |

### 2.1 계획 시각 `planned_start`

- 이번 입력 범위는 `POST /api/plans`의 multipart `file` CSV다. Excel 파일 업로드는 제외한다.
- CSV는 `HH:mm:ss`(한국 시각) 또는 빈 값만 받는다. `09:00:00`, `00:00:00`, `23:59:59`는 허용한다.
- `09:00`, `9:00:00`, `24:00:00`, `09:60:00`, `09:00:60`, 날짜·시간대가 포함된 ISO 값은 `planned_start` 행 오류다.
- 발행할 때 **저장된 최초 업로드 시각의 KST 날짜**를 붙인다. 2026-11-16 KST에 업로드한 `09:00:00`은 `2026-11-16T09:00:00+09:00`이다. 빈 값은 JSON `null`이다.
- 다음 날 발행하거나 같은 파일을 다시 올려 중복 처리해도 최초 업로드 시각과 날짜를 유지한다. UTC 날짜 대신 KST 날짜를 사용한다. 예를 들어 업로드 시각이 `2026-11-15T15:30:00Z`이면 날짜는 `2026-11-16`이다.

### 2.2 우선순위 `priority`

- CSV는 기준정보 투입 계획 시트와 같은 `보통`, `긴급`만 받는다.
- 빈 값, `높음`, `낮음`, 숫자와 그 밖의 값은 `priority` 행 오류다. 기본값으로 대체하지 않는다.
- MQTT에는 `보통` → `0`, `긴급` → `1`로 변환한다. 문자열이 아닌 JSON 숫자로 보낸다.
- 시각·우선순위를 포함해 읽을 수 있는 모든 행을 끝까지 검사하고 오류를 모두 반환한다. 오류가 하나라도 있으면 계획을 저장하지 않는다.

### 2.3 행 번호 `row` (미정 → 권장안)

`interface.md` §6에는 "파일 행 검증은 `row`를 더한다"만 있고, 세는 법은 없다.

**[제안]** 엑셀에서 보이는 줄 번호와 같게 센다. 프론트 PR #20도 이렇게 가정했다.
- 헤더(열 이름 줄) = **1행**, 첫 데이터 = **2행**.
- 열 이름 오류: `row: 1`, `field` = 문제 열 이름.
- 파일 전체 오류는 **`row: null`, `field: "file"`**: 빈 파일, 헤더만 있고 데이터 없음, 인코딩, CSV 문법(닫히지 않은 따옴표), 크기 초과.
- 행 번호는 **CSV 레코드 순번**이다. `note` 안에 따옴표로 감싼 줄바꿈이 있어도 한 행으로 센다.

### 2.4 같은 파일, 같은 `plan_id`

- **같은 파일 = 파일 해시가 같음. 계획은 한 건만 생긴다 [계약 §4, PM 확정].**
  - **[제안]** 해시는 올린 파일 바이트 그대로(BOM 포함)의 SHA-256이다.
  - 그래서 줄 끝(CRLF/LF)만 달라도 다른 파일로 본다.
  - 동시에 두 번 올려도 DB `UNIQUE(file_hash)`로 한 건만 남는다.
- **같은 파일을 다시 올림:** `200`, `duplicate: true`. 그 파일로 만든 계획을 돌려준다 **[제안, 프론트 가정과 같음]**. 그 사이 발행했더라도 오류가 아니다.
- **같은 `plan_id`, 다른 파일 [제안]:** 발행 여부에 관계없이 `409 CONFLICT`다. 기존 계획을 덮어쓰지 않으며 이번 구현의 `version`은 `1`이다. 프론트 가짜 구현은 이 경우를 400 형태의 검증 오류(`row: 2`, `field: plan_id`)로 다룬다.

### 2.5 예시

요청:

```http
POST /api/plans
Content-Type: multipart/form-data; boundary=...
X-XSRF-TOKEN: ...

(file = plan.csv)
plan_id,seq,spec,qty,planned_start,priority,note
PLAN-261116-01,1,CARGO,6,09:00:00,보통,
PLAN-261116-01,2,CHASSIS,1,09:26:00,긴급,샤시캡은 셀 없이 BF → Q1
```

새 계획, `201` **[제안]**:

```json
{"plan_id":"PLAN-261116-01","version":1,"status":"VALIDATED","row_count":2,"total":7,
 "created_at":"2026-11-16T17:40:12.345+09:00","released_at":null,"duplicate":false}
```

같은 파일을 다시 올림, `200` **[제안]**:

```json
{"plan_id":"PLAN-261116-01","version":1,"status":"VALIDATED","row_count":2,"total":7,
 "created_at":"2026-11-16T17:40:12.345+09:00","released_at":null,"duplicate":true}
```

- `row_count` = 데이터 행 수, `total` = `qty` 합계.
- 프론트가 읽는 필드는 `plan_id`, `row_count`, `duplicate`다. `version`, `status`, `total`은 더 보내는 필드다.

행 검증 실패, `400` **[계약 형식]**:

```json
{"status":400,"code":"PLAN_INVALID","message":"투입 계획에 틀린 행이 2개 있습니다","errors":[
  {"row":3,"field":"spec","reason":"사양 시트에 없는 사양입니다 (S9)"},
  {"row":5,"field":"seq","reason":"순번 2가 4행과 겹칩니다"}
],"ts":"2026-11-16T17:40:12.345+09:00"}
```

파일 전체 오류, `400` **[제안]**:

```json
{"status":400,"code":"PLAN_INVALID","message":"투입 계획 파일을 읽을 수 없습니다","errors":[
  {"row":null,"field":"file","reason":"UTF-8 CSV가 아닙니다. 엑셀에서 'CSV UTF-8'로 저장해 주세요"}
],"ts":"2026-11-16T17:40:12.345+09:00"}
```

열 이름 오류, `400` **[제안]**:

```json
{"status":400,"code":"PLAN_INVALID","message":"투입 계획의 열 이름이 양식과 다릅니다","errors":[
  {"row":1,"field":"qty","reason":"없는 열: qty"}
],"ts":"2026-11-16T17:40:12.345+09:00"}
```

같은 `plan_id`, 다른 파일, `409` **[제안]**:

```json
{"status":409,"code":"CONFLICT","message":"이미 같은 plan_id의 다른 파일이 있습니다 (PLAN-261116-01). 새 plan_id로 올려 주세요","errors":[],"ts":"2026-11-16T17:41:00.000+09:00"}
```

## 3. 목록 `GET /api/plans`

```json
{"items":[
  {"plan_id":"PLAN-261116-02","version":1,"status":"VALIDATED","row_count":3,"total":9,
   "created_at":"2026-11-16T17:40:12.345+09:00","released_at":null},
  {"plan_id":"PLAN-261116-01","version":1,"status":"RELEASED","row_count":5,"total":14,
   "created_at":"2026-11-16T17:20:03.120+09:00","released_at":"2026-11-16T17:25:40.002+09:00"}
],"total":2}
```

- 순서: `created_at` 최근 것이 위 **[제안]**. 페이지 나누기는 없다.
- `status` 값 **[제안]**:
  - `VALIDATED`: 검증·저장됨, 발행 전.
  - `RELEASED`: 발행함.
  - 이번 통합에서는 이 둘만 나온다.
  - `DONE`(모두 완료)과 `CANCELLED`는 진행률·취소 기능과 함께 나중에 한다.
- `released`, `done`은 보내지 않는다 **[PM: 진행률 제외]**.

## 4. 발행 `POST /api/plans/{plan_id}/releases`

- 해당 `plan_id`로 저장한 계획을 발행한다.
- 성공 `200`: 목록 항목과 같은 모양이고 `status: "RELEASED"`다 **[제안, 프론트 가정과 같음]**.

```json
{"plan_id":"PLAN-261116-01","version":1,"status":"RELEASED","row_count":5,"total":14,
 "created_at":"2026-11-16T17:20:03.120+09:00","released_at":"2026-11-16T17:25:40.002+09:00"}
```

| 경우 | 응답 | 근거 |
| --- | --- | --- |
| 없는 `plan_id` | `404 NOT_FOUND`, "계획을 찾을 수 없습니다." | **[계약 §6]** |
| 이미 `RELEASED` | `409 CONFLICT`, "이미 발행된 계획입니다." | **[PM·계약 §6]** |
| 두 사람이 동시에 발행 | 한 명만 `200`, 다른 사람은 `409` | **[제안]** 상태를 `VALIDATED`→`RELEASED`로 바꾸는 조건부 UPDATE |
| MQTT 발행 실패(브로커 연결 없음, 5초 안에 PUBACK 없음) | `503`, 새 코드(예: `MQTT_UNAVAILABLE`). 상태는 `VALIDATED` 그대로(DB 롤백) | **[제안]** |

**MQTT 실패와 재시도 [제안]**
- 서버는 자동으로 다시 보내지 않는다. 화면이 `503`을 보이고 사용자가 [발행]을 다시 누른다.
- 상태가 `VALIDATED`로 남아 있으므로 다시 눌러도 발행이 두 번 기록되지 않는다.
- PUBACK을 받지 못해도 브로커가 메시지를 받았을 수 있다. 재시도는 같은 `msg_id`·`plan_id`·`version`·`items`를 보내고 `ts`만 갱신한다.
  - FMS는 "같은 version, 같은 내용이면 무시"한다.
  - 생산 시뮬레이터는 "같은 `plan_id` 재발행 → 중복 투입 없음"을 계획하고 있다(`docs/plan/T3-18.md`).

### 4.1 MQTT 메시지 `ontrack/v1/plan/released`

- retained, QoS 1 **[계약 §2, PM]**.
- 본문 `{msg_id, ts, plan_id, version, items}` **[계약 §3.6]**.
- `items`는 `seq` 순서이고, `{seq, spec, qty, planned_start, priority}`만 넣는다. `note`는 넣지 않는다.

```json
{"msg_id":"6f1c2a9e-3b7d-4f0a-9c51-2e8d7b4a1f03","ts":"2026-11-16T17:25:40.002+09:00","plan_id":"PLAN-261116-01","version":1,"items":[
  {"seq":1,"spec":"CARGO","qty":6,"planned_start":"2026-11-16T09:00:00+09:00","priority":0},
  {"seq":2,"spec":"PASSENGER","qty":2,"planned_start":"2026-11-16T09:12:00+09:00","priority":0},
  {"seq":3,"spec":"CARGO","qty":4,"planned_start":"2026-11-16T09:16:00+09:00","priority":0},
  {"seq":4,"spec":"WAV","qty":1,"planned_start":"2026-11-16T09:24:00+09:00","priority":1},
  {"seq":5,"spec":"CHASSIS","qty":1,"planned_start":null,"priority":0}
]}
```

- 위 예시는 최초 업로드 날짜가 KST 2026-11-16인 계획을 2.1·2.2 규칙대로 변환한 계약 예시다. 실제 발행을 캡처한 JSON은 아니다. seq 5의 `null`은 `planned_start`를 비운 행의 예시다.
- `msg_id`는 동일 계획을 재시도할 때 유지되는 UUID다.

**받는 쪽이 읽는 필드**

| 받는 쪽 | 필수 | 형식 요구 | 근거 |
| --- | --- | --- | --- |
| FMS (예림, T3-10) | `plan_id`, `version`, `items[].seq/spec/qty` | `planned_start`는 시간대가 있는 ISO 또는 `null`. `priority`는 정수 또는 없음. `seq`가 겹치거나 형식이 틀리면 계획 전체를 버린다. `msg_id`·`ts`는 읽지 않는다 | `fms/docs/INTEGRATION_GUIDE.md`, `PlanParser.java` (`origin/feat/T3-10-fms`) |
| 생산 시뮬레이터 (승재, T3-18) | 무엇을 몇 대(`spec`, `qty`), 순서 | **[확인 필요]** 코드가 아직 저장소에 없다. 계획 문서만 있다(`docs/plan/T3-18.md`) | `docs/plan/T3-18.md` |

- **이번 범위 밖:** `vehicle/event`의 `BODY_REGISTERED` 발행. 이 이벤트는 설비 DAS·시뮬레이터가 보낸다(§3.5).

### 4.2 MQTT 연결 (서버 구현 메모)

- **[PM]** M8의 구독 연결과 분리된 발행 클라이언트를 쓴다. 기본 발행 client ID는 `ontrack-pub-1`이고 서버 번호에 따라 달라진다.
- `ontrack.tracking.enabled=false`이면 MQTT 연결이 없다. 이때 발행은 `503`이다 **[제안]**.
- retained는 토픽당 마지막 메시지 하나만 남는다. 계획을 둘 이상 발행하면 나중에 접속한 구독자는 **마지막 계획만** 받는다.

## 5. 저장 (Flyway V4)

- V3은 M9(경보)가 쓴다. 계획 표는 [V4__create_production_plan.sql](../../backend/src/main/resources/db/migration/V4__create_production_plan.sql)이다. PM이 변경안(`docs/design/plan-schema.sql`)을 리뷰·승인했고(11/16), 내용을 바꾸지 않고 옮겼다(AGENTS.md §6·§10). 바꿀 내용은 새 마이그레이션(V5~)으로 더한다.
- 계획에는 `UNIQUE(plan_id)`와 `UNIQUE(file_hash)`, 계획 행에는 `UNIQUE(plan_id, seq)`와 `UNIQUE(plan_id, row_no)`를 둔다.
- 발행은 감사 로그 대상이다(`interface.md` §5). 감사 로그 표가 아직 없으므로 로그로만 남긴다 **[제안]**.

### 5.1 V4가 반영되는 조건

V4는 OnTrack 서버가 시작할 때 Spring Boot의 Flyway가 반영한다. 사람이 SQL을 직접 실행하지 않는다.

| 조건 | 결과 |
| --- | --- |
| `spring.flyway.enabled`가 켜져 있다(기본값 켜짐. `src/test/resources`의 테스트 기본값만 꺼져 있다) | 꺼져 있으면 V4가 반영되지 않고, 계획 API는 `501 NOT_IMPLEMENTED`다 |
| 서버가 붙는 DB(`DB_URL`, 기본 `compose.yml`의 db)가 비어 있다 | V1~V4를 차례로 반영한다 |
| 서버가 붙는 DB에 V1~V3이 이미 반영되어 있다(`flyway_schema_history`) | V4만 더한다. 기존 데이터는 그대로다 |
| V4까지 반영된 DB로 다시 시작한다 | 아무것도 반영하지 않는다 |
| 예전 변경안(`plan-schema.sql`)을 같은 DB에 손으로 실행해 `production_plan`이 이미 있다 | V4가 `relation already exists`로 실패하고 서버가 뜨지 않는다. 그 DB의 두 계획 표를 지운 뒤 다시 시작한다(지우기 전에 담당자와 확인) |

- 반영 확인: `SELECT version FROM flyway_schema_history ORDER BY installed_rank;`에 `4`가 있어야 한다.
- 검증: 일회용 PostgreSQL 17(Testcontainers)에서 빈 DB와 V1~V3 DB 두 경우를 확인한다(`PlanMigrationPostgresTest`). V4 뒤 HTTP 흐름(업로드 201, 같은 파일 200, 목록 200, 발행 200, 재발행 409)은 `PlanApiPostgresTest`가 가짜 MQTT 발행기로 확인한다.

## 6. 프론트가 확인할 항목

1. 업로드 성공이 `201`(새 계획)과 `200`(`duplicate: true`) 둘이다. 응답 본문에는 `version`, `status`, `total`이 더 있다.
2. 행 번호는 헤더 = 1행이다. 파일 전체 오류는 `row: null`, `field: "file"`이다. 헤더만 있고 데이터가 없을 때 가짜 구현은 `row: 2`를 쓰지만, 서버는 `null`이다.
3. 오류 설명 필드는 `reason`이다(`message`가 아님).
4. 같은 `plan_id`에 다른 파일을 올리면 `409 CONFLICT`다. 가짜 구현은 400 형태의 검증 오류다. `uploadPlan`은 400만 결과로 바꾸므로, 409는 오류 메시지로 보이게 된다.
5. 목록에 `released`, `done`이 없다. 진행률 칸은 이번 통합에서 숨긴다. 숨기지 않으면 `0/total`로 보인다.
6. `status`는 `VALIDATED`, `RELEASED`만 나온다.
7. CSV `planned_start`는 `HH:mm:ss` 또는 빈 값만 허용한다. ISO 형식과 초 없는 시각은 거부한다. `priority`는 `보통`·`긴급`만 허용하고 빈 값도 거부한다.
8. 발행 실패 `503`(새 코드)이 생길 수 있다. 지금 화면은 "발행하지 못했습니다: …"로 보이고, 그대로 두면 된다.
