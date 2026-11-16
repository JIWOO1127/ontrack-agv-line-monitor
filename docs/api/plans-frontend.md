# 투입 계획·발행 이력 프론트 구현 요청서 (T3-11, S01·M10)

- 대상: 투입 계획 화면(`/plans`) 프론트 작업자. 프론트 PR #20 `frontend/src/api/plans.js`·`mappers.js` 기준으로 쓴다.
- 작성: 2026-11-16, `feat/T3-11-plan-upload-release` 작업 트리 기준.
- 상세 근거: `docs/api/plans.md`(API 초안), `docs/design/plan-store.md`(저장·목록), `docs/design/plan-release.md`(발행), `docs/design/interface.md` §3.6·§4~§6(계약).
- 표시: **[계약]** interface.md에 있음, **[PM]** PM 결정, **[제안]** 팀 확인 전(바뀔 수 있음).

2026-11-16에 `feat/T3-24-master-data-admin` HEAD `206a82d`의 `PlanController`·DTO·저장소와 현재 프론트를 다시 대조했다. 아래 제안 표시는 현재 구현에서 채택한 동작이다. `PlansView.vue`, `api/plans.js`, `PlanList.vue`에 업로드·검증·발행·목록 연동이 있으므로 기존 화면을 활용해 아래 완료 항목을 확인하도록 요청한다. 차량별 실제 투입·공정 이력은 [투입 이력 요청서](input-history-frontend.md), 전체 문서 경로는 [프론트 구현 요청 안내](frontend-requests.md)에 있다.

## 0. 서버 모드 사용 조건

업로드·목록·발행 API를 구현했다. 계획 표는 Flyway V4(`backend/src/main/resources/db/migration/V4__create_production_plan.sql`)로 서버가 시작할 때 반영된다. 반영 조건은 `docs/api/plans.md` §5.1에 있다. V4가 반영되지 않은 DB(Flyway를 끈 경우 등)에서는 저장·조회·발행이 `501 NOT_IMPLEMENTED`이고, 잘못된 CSV는 먼저 `400 PLAN_INVALID`를 반환한다.

## 1. 공통

- 세 요청 모두 로그인 필요. 권한은 **OPERATOR, ADMIN** **[계약 §5]**. 로그인하지 않으면 `401 UNAUTHENTICATED`.
- POST 두 개는 CSRF 헤더(`X-XSRF-TOKEN`)가 없으면 `403 FORBIDDEN`(`docs/api/auth.md`). 지금 `http.js`의 `request()`가 붙이므로 따로 할 일은 없다.
- 업로드는 `FormData`로 보낸다. `Content-Type`을 직접 넣지 않는다(브라우저가 boundary를 붙인다). PR #20 `uploadPlan`이 이미 그렇게 한다.
- JSON 필드는 snake_case. 시각은 `+09:00`, 밀리초까지(`2026-11-16T17:40:12.345+09:00`).
- 오류는 모두 한 형식 **[계약 §6]**: `{status, code, message, errors, ts}`. 투입 계획 검증 오류만 `errors` 항목에 `row`가 있다.

## 2. 업로드 `POST /api/plans`

요청: `multipart/form-data`, 파일 필드 이름 **`file`** **[PM]**. CSV만 받는다(Excel 파일 제외) **[계약 §4]**.

### 2.1 CSV 규칙 (화면 안내 문구에 쓸 것)

- 인코딩 UTF-8(BOM 허용). 엑셀에서는 **"CSV UTF-8"로 저장**. 엑셀 기본 CSV(CP949)는 거부된다 **[제안]**.
- 열: `plan_id, seq, spec, qty, planned_start, priority, note` **[계약 §4]**. 빠진 열, 양식에 없는 열, 같은 열 두 번은 거부. 열 순서는 보지 않는다 **[제안]**.
- **파일 하나 = 계획 하나(`plan_id` 하나)** **[제안]**.

| 열 | 필수 | 규칙 |
| --- | --- | --- |
| `plan_id` | 예 | 모든 행이 같은 값. 영문·숫자·`-`·`_`, 40자 이하 **[제안]** |
| `seq` | 예 | 1 이상 정수, 파일 안에서 겹치지 않음 **[계약]** |
| `spec` | 예 | 기준정보 사양 시트의 `spec_code`(`GET /api/master-data/specs`의 `rows[].spec_code`). 대소문자 구분 **[계약]** |
| `qty` | 예 | 1 이상 정수 **[계약]** |
| `planned_start` | 아니오 | `HH:mm:ss`(예: `09:00:00`) 또는 빈 값. `09:00`, `9:00:00`, `24:00:00`, 날짜가 붙은 값은 오류 **[계약 §4]** |
| `priority` | 예 | `보통` 또는 `긴급`. 빈 값도 오류 **[계약 §4]** |
| `note` | 아니오 | 쉼표가 있으면 큰따옴표로 감싼다(`"셀 없이, BF → Q1"`) |

- 사양 목록은 서버에 박혀 있지 않다. 그때 활성인 기준정보 사양 시트로 검사한다. 가짜 모드도 `fetchMasterSheets()`의 `specs`로 검사하므로 같은 방식이다.

### 2.2 성공 응답 [제안]

| 경우 | 상태 | `duplicate` |
| --- | --- | --- |
| 새 계획 | `201` | `false` |
| 같은 파일(바이트가 같음)을 다시 올림 | `200` | `true`. 처음 만든 계획을 그대로 돌려준다. 그 사이 발행했어도 오류가 아니다 |

```json
{"plan_id":"PLAN-261116-01","version":1,"status":"VALIDATED","row_count":2,"total":7,
 "created_at":"2026-11-16T17:40:12.345+09:00","released_at":null,"duplicate":false}
```

- `row_count` = 데이터 행 수, `total` = 그 계획의 `qty` 합계.
- `mapPlanCheck`가 읽는 `plan_id`, `row_count`, `duplicate`가 모두 있다. `ok`는 보내지 않는다(`errors`가 없으니 `true`로 계산된다).
- 응답에는 `created_at`과 `released_at`도 들어 있다(`PlanUploadResponse` = 목록 항목 + `duplicate`).
- 같은 파일 판정은 바이트 그대로 비교한다. 줄 끝(CRLF/LF)만 바꿔 다시 저장해도 다른 파일이다 → 2.4의 `409`가 된다.

### 2.3 검증 실패 `400 PLAN_INVALID` [계약]

오류가 하나라도 있으면 아무것도 저장하지 않는다. 읽을 수 있는 행은 끝까지 검사해서 **오류를 모두** 돌려준다.

```json
{"status":400,"code":"PLAN_INVALID","message":"투입 계획에 틀린 행이 2개 있습니다","errors":[
  {"row":3,"field":"spec","reason":"사양 시트에 없는 사양입니다 (TRUCK)"},
  {"row":4,"field":"seq","reason":"순번이 3행과 겹칩니다 (2)"},
  {"row":4,"field":"qty","reason":"1 이상 정수여야 합니다"}
],"ts":"2026-11-16T17:40:12.345+09:00"}
```

**행 번호 `row` [제안]** — 엑셀에 보이는 줄 번호와 같다.

| 오류 | `row` | `field` |
| --- | --- | --- |
| 데이터 행 | 헤더 = 1, 첫 데이터 = **2** | 틀린 열 이름 |
| 열 이름 오류(빠짐·모름·중복) | `1` | 문제 열 이름 |
| 파일 전체(빈 파일, 헤더만 있음, UTF-8 아님, 닫히지 않은 따옴표) | **`null`** (키는 있고 값이 JSON `null`) | `"file"` |

- 빈 줄은 건너뛰지만 번호는 센다. `note` 안의 줄바꿈(따옴표 안)은 한 행으로 센다.
- 오류 순서: 행 오름차순, 같은 행이면 열 순서.
- `reason`은 사람이 읽을 문장이다. 화면은 그대로 보여 주고, 오류 코드와 `field`로 분기한다.
- 오류 설명 필드 이름은 **`reason`**이다(`message`가 아님). `mapPlanCheck`는 둘 다 받으므로 그대로 둬도 된다.
- `file` 필드가 아예 없으면 `400 VALIDATION_ERROR`, `errors: [{"field":"file","reason":"..."}]` **[제안]**. `uploadPlan`이 이미 `VALIDATION_ERROR`도 결과로 바꾼다.

현재 가짜·서버 구현 모두 헤더만 있는 파일을 `row: null, field: "file"`로 표시한다. 파일 전체 오류를 데이터 행 오류와 함께 처리한다.

### 2.4 같은 `plan_id`, 다른 파일 `409 CONFLICT` [제안]

```json
{"status":409,"code":"CONFLICT","message":"이미 같은 plan_id의 다른 파일이 있습니다 (PLAN-261116-01). 새 plan_id로 올려 주세요","errors":[],"ts":"2026-11-16T17:41:00.000+09:00"}
```

- **발행 여부와 상관없이 409**다. 현재는 계획 ID당 한 버전을 저장하므로 `version`은 `1`이다.
- 현재 가짜·서버 구현 모두 이 경우 `409 CONFLICT`를 던진다. 화면에서 `message`를 오류 문구로 보여 주면 된다.

## 3. 목록 `GET /api/plans`

```json
{"items":[
  {"plan_id":"PLAN-261116-02","version":1,"status":"VALIDATED","row_count":3,"total":9,
   "created_at":"2026-11-16T17:40:12.345+09:00","released_at":null},
  {"plan_id":"PLAN-261116-01","version":1,"status":"RELEASED","row_count":5,"total":14,
   "created_at":"2026-11-16T17:20:03.120+09:00","released_at":"2026-11-16T17:25:40.002+09:00"}
],"total":2}
```

- 바깥 `total` = 계획 건수, 항목 `total` = 그 계획의 `qty` 합계. 이름이 같으니 섞지 않는다.
- 순서: `created_at` 최근 것이 위 **[제안]**. 페이지 나누기 없음.
- 현재 가짜·서버 계획의 `status`는 **`VALIDATED`, `RELEASED` 두 가지**다 **[제안]**.
- **진행률(`released`, `done`)은 보내지 않는다 [PM].** 현재 `mapPlanItem`은 누락된 값을 `null`로 보존하며 `PlanList.vue`는 값이 있는 경우에만 진행률 열을 표시한다. 이 처리를 유지한다.
- 올린 시각(`created_at`), 발행 시각(`released_at`), 상태로 계획 업로드·발행 기록을 표시한다. `released_at: null`은 발행 전으로 표시한다.
- 목록에는 CSV 행별 `planned_start`, `priority`, `note`가 없다. 현재 계획 상세·행 조회 API도 없으므로 행별 내용을 다시 보여 주는 화면은 백엔드 계약이 추가된 뒤 연결한다.
- 목록 API는 서버 검색·기간 필터·페이지 파라미터를 제공하지 않는다. 받은 목록의 화면 검색·필터를 추가할 경우 해당 범위에서 처리한다.

## 4. 발행 `POST /api/plans/{plan_id}/releases`

본문 없음. 성공 `200` + 목록 항목 하나(`status: "RELEASED"`, `released_at` 있음) **[제안]**. `releasePlan`이 기대하는 모양과 같다.

| 경우 | 응답 | 화면 |
| --- | --- | --- |
| 성공 | `200`, 계획 1건 | 목록을 다시 받거나 그 항목만 바꾼다 |
| 없는 `plan_id` | `404 NOT_FOUND` **[계약 §6]** | 오류 문구 |
| 이미 발행함(두 사람이 동시에 눌러 늦은 쪽 포함) | `409 CONFLICT` **[PM·계약 §6]** | "이미 발행됨"을 보이고 목록을 새로 받는다 |
| MQTT 브로커 연결 없음 / 수신 확인 안 됨 | `503 MQTT_UNAVAILABLE` **[제안, 새 코드]** | `message`를 보인다. 상태는 `VALIDATED` 그대로라 **[발행]을 다시 눌러도 된다**(같은 메시지로 다시 보내므로 두 번 투입되지 않는다) |

- 서버는 자동으로 다시 보내지 않는다. 다시 시도는 사용자가 버튼으로 한다.
- 지금 화면의 "발행하지 못했습니다: …" 처리로 503을 보여도 된다. 버튼을 다시 누를 수 있게만 둔다.
- 발행 `409`를 받으면 목록을 다시 조회해 최신 상태를 표시한다. 이미 발행된 계획은 목록에서 발행 버튼을 숨기거나 비활성화한다.
- MQTT 메시지 생성과 전송은 백엔드가 수행한다. CSV `planned_start`에는 최초 업로드 KST 날짜를 붙이고, 빈 값은 `null`, `priority`는 보통 `0`·긴급 `1`로 변환해 retained·QoS 1로 발행한다. 프론트는 발행 REST 요청의 결과를 표시한다.

## 5. 프론트 확인 목록

1. 업로드 성공이 `201`(새 계획)과 `200`(`duplicate: true`) 두 가지다. 둘 다 성공으로 처리한다.
2. 파일 전체 오류는 `row: null`, `field: "file"`. 행 번호 칸에 "파일" 등으로 표시한다.
3. 업로드 `409 CONFLICT`(같은 `plan_id`, 다른 파일)는 400이 아니라 예외로 온다.
4. 목록에서 진행률 칸을 숨긴다(`released`·`done` 없음). `status`는 `VALIDATED`·`RELEASED`만.
5. 발행 `503`은 다시 시도할 수 있는 오류다.
6. 화면 안내: "엑셀은 'CSV UTF-8'로 저장", 시각은 `HH:mm:ss`, 우선순위는 `보통`·`긴급`.

## 6. 시험용 파일

- 정상: `docs/design/fixtures/plan/plan-it-ok.csv` (3행, `qty` 합계 4)
- 실패: `docs/design/fixtures/plan/plan-it-invalid.csv` (오류 7건, 틀린 행 6개, `docs/plan/T3-11-plan-it.md` 1장에 기대 오류 표)

## 7. 이력 화면 연동과 완료 확인

- [ ] 정상 CSV 업로드, 빈 파일·헤더·행 검증 오류를 현재 API 응답으로 표시한다.
- [ ] 같은 파일 재업로드 `200 duplicate:true` 후 기존 계획과 시각을 표시한다.
- [ ] 같은 계획 ID의 다른 파일 `409`를 화면에 표시한다.
- [ ] 발행 확인 취소 시 요청을 보내지 않고, 처리 중 중복 클릭을 막는다.
- [ ] 발행 성공·409 뒤 목록을 재조회한다. 503·501은 성공으로 표시하지 않고 서버 `message`를 안내한다.
- [ ] 업로드·발행 시각과 상태를 표시하며, 누락된 진행률을 `null`로 유지한다.
- [ ] 실제 투입된 차량은 차량 조회 응답의 `registered_at`, `plan_id`, `plan_seq`로 표시한다. [투입 이력 요청서](input-history-frontend.md)

이번 문서 정리에서는 백엔드 API를 실행하지 못함. API 동작은 현재 컨트롤러·DTO·서비스·기존 테스트 코드를 대조했다.
