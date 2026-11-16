# 투입 계획 저장·목록 (T3-11, S01·M10)

- 상태: **초안 (11/16)**. V4 표는 PM 리뷰·승인(11/16) 뒤 Flyway V4로 옮겼다(AGENTS.md §6·§10).
- 범위: 검증을 통과한 계획의 저장, 같은 파일·같은 `plan_id` 처리, `GET /api/plans` 목록. CSV 파서·검증기, 컨트롤러, MQTT 발행은 다른 담당이다.
- 상위 문서: `docs/api/plans.md`(API 초안), `docs/design/interface.md` §3.6·§4·§5·§6.
- 표시: **[계약]** = interface.md에 있음, **[PM]** = PM이 정함, **[제안]** = 팀 확인 필요.

## 1. 파일과 타입

| 파일 | 하는 일 |
| --- | --- |
| `backend/src/main/resources/db/migration/V4__create_production_plan.sql` | Flyway V4. 승인된 변경안(예전 `docs/design/plan-schema.sql`)을 그대로 옮겼다 |
| `plan/domain/ValidatedPlan`, `PlanLine`, `Priority` | 검증기 → 저장 서비스로 넘기는 공유 타입. 검증기 테스트에 맞춘 모양 |
| `plan/domain/StoredPlan`, `PlanStatus`, `FileHash` | 저장된 계획, 상태, 파일 해시 |
| `plan/repository/PlanRepository`, `JdbcPlanRepository` | 표 읽기·쓰기 |
| `plan/service/PlanStoreService` | `save(byte[] fileBytes, ValidatedPlan plan, Long uploadedBy)` → `PlanSaveResult(StoredPlan plan, boolean duplicate)` |
| `plan/service/PlanConflictException` | 같은 `plan_id`인데 다른 파일인 경우. `planId()`를 가진다 |
| `plan/service/PlanQueryService` | `list()` → `PlanListResponse` |
| `plan/dto/PlanResponse`, `PlanListResponse`, `PlanUploadResponse` | 응답 모양 (3장) |

- `PlanLine(row, seq, spec, qty, plannedStart, priority, note)`: `row`는 CSV 행 번호(헤더 = 1행), `plannedStart`는 `LocalTime`(빈 값은 `null`).
- `Priority`: `NORMAL`(CSV `보통`, MQTT `0`), `URGENT`(CSV `긴급`, MQTT `1`). `fromCsv(String)`, `mqttValue()`.
- **발행 서비스가 쓰는 것:** `PlanRepository.findByPlanId(planId)` → `StoredPlan`(`version`, `status`, `uploadDateKst()`), `PlanRepository.findRows(planId)` → `seq` 오름차순 `PlanLine` 목록. `planned_start`는 `uploadDateKst()` + `plannedStart` + `+09:00`이다 **[계약 §4]**.
- 발행 상태 변경: `PlanRepository.markReleased(planId, releasedAt)` = `VALIDATED`인 행만 `RELEASED`로 바꾸는 조건부 UPDATE(바뀐 행 0이면 false). 트랜잭션 경계와 재시도는 `docs/design/plan-release.md`.

## 2. 저장 규칙

| 규칙 | 근거 |
| --- | --- |
| 같은 파일을 두 번 올려도 계획은 하나다. 같은 파일 = 파일 해시가 같음 | **[계약 §4, PM]** |
| 파일 해시 = 올린 바이트 그대로(BOM·줄 끝 포함)의 SHA-256, 소문자 16진수 | **[제안]** (plans.md §2.4와 같음) |
| 계획과 모든 행은 한 트랜잭션이다. 행에서 실패하면 계획도 남지 않는다 | **[계약 §4]** "하나라도 틀리면 저장하지 않음"의 연장 |
| 최초 업로드 시각을 `timestamptz`로 남기고, 같은 파일을 다시 올려도 바꾸지 않는다 | **[계약 §4]** |
| 같은 파일 재전송: 기존 계획을 `duplicate: true`로 돌려준다. 그 사이 발행했어도 오류가 아니다 | **[제안]** |
| **같은 `plan_id`에 다른 파일: 발행 여부와 상관없이 `409 CONFLICT`. 기존 계획은 그대로다** | **[제안]** — DB는 `UNIQUE(plan_id)` |
| 계획 행 자연키: `UNIQUE(plan_id, seq)`, `UNIQUE(plan_id, row_no)` | `seq` 중복 금지는 **[계약 §4]** |

**동시 요청.** 서비스는 먼저 조회하지 않고 바로 `INSERT ... ON CONFLICT DO NOTHING RETURNING id`를 실행한다.

- 같은 키를 넣는 다른 트랜잭션이 아직 끝나지 않았으면 PostgreSQL이 그 트랜잭션이 끝날 때까지 기다린 뒤 판단한다.
- 넣지 못했으면 해시로 다시 찾는다. 있으면 `duplicate`이고, 없고 `plan_id`가 있으면 충돌이다.
- 그래서 같은 파일이 동시에 두 번 와도 한 세트만 남고, 해시 중복과 `plan_id` 충돌이 구분된다. `PlanStorePostgresTest`가 두 요청을 INSERT 직전에 맞춰 세우고 확인한다.

**`planned_start` 열이 `time`인 이유.** CSV 값은 날짜 없는 KST 벽시계 시각이라 한 시점(instant)이 아니다. 시점인 `created_at`·`released_at`은 `timestamptz`다(AGENTS.md §6). 리뷰에서 `timestamptz`로 바꾸자고 하면, 저장할 때 업로드 KST 날짜를 붙여 넣는 방법도 있다.

## 3. 응답 모양

**목록 `GET /api/plans` — OPERATOR·ADMIN [계약 §4·§5].** 지금 `SecurityConfig`의 `anyRequest().authenticated()`로 두 역할 모두 통과한다.

- 바깥 `total` = **계획 건수**(= `items` 개수, 페이지 나누기 없음) **[계약 §4 목록 형식]**.
- 항목 `total` = **그 계획의 `qty` 합계**(계획 대수) **[제안]**. 프론트 `mapPlanItem`이 `total`을 이 뜻으로 읽는다.
- 항목 `row_count` = 데이터 행 수 **[제안]**.
- 순서: `created_at` 최근 것이 위, 같으면 나중에 넣은 것이 위 **[제안]**.
- `released`, `done`(진행률)은 보내지 않는다 **[PM]**. 프론트 매퍼는 없으면 `0`으로 채우므로, 화면에서 진행률 칸을 숨겨야 한다.
- 시각은 `+09:00`, 밀리초까지다.

```json
{"items":[
  {"plan_id":"PLAN-261116-02","version":1,"status":"VALIDATED","row_count":3,"total":9,
   "created_at":"2026-11-16T17:40:12.345+09:00","released_at":null},
  {"plan_id":"PLAN-261116-01","version":1,"status":"RELEASED","row_count":5,"total":14,
   "created_at":"2026-11-16T17:20:03.12+09:00","released_at":"2026-11-16T17:25:40.002+09:00"}
],"total":2}
```

- 빈 목록: `{"items":[],"total":0}`.
- 밀리초 끝자리 0은 Jackson이 뺀다(`.120` → `.12`). ISO-8601로는 같은 값이다.

**업로드 성공 `POST /api/plans` [제안].** 목록 항목에 `duplicate`를 더한 모양(`PlanUploadResponse`). 새 계획은 `201`, 같은 파일 재전송은 `200`.

```json
{"plan_id":"PLAN-261116-01","version":1,"status":"VALIDATED","row_count":2,"total":7,
 "created_at":"2026-11-16T17:40:12.345+09:00","released_at":null,"duplicate":false}
```

**같은 `plan_id`, 다른 파일 `409` [제안].** 전역 예외 처리기에서 `PlanConflictException`을 `CONFLICT`로 바꾼다.

```json
{"status":409,"code":"CONFLICT","message":"이미 같은 plan_id의 다른 파일이 있습니다 (PLAN-261116-01). 새 plan_id로 올려 주세요","errors":[],"ts":"2026-11-16T17:41:00.000+09:00"}
```

## 4. 시험

`PlanStorePostgresTest`: Testcontainers PostgreSQL 17에 Flyway V1~V4를 반영하고, `@Transactional` 프록시를 거쳐 확인한다. Docker가 없으면 건너뛰고, CI에서는 항상 돈다.

| 경우 | 테스트 |
| --- | --- |
| 정상 저장, `timestamptz`, `created_by` | `검증된_계획과_모든_행을_저장하고_최초_업로드_시각을_남긴다` |
| 행 `seq` 순서로 읽기 | `발행_서비스는_행을_seq_오름차순으로_모든_값과_함께_읽는다` |
| 같은 파일 재전송, 최초 시각 유지 | `같은_파일을_다시_올리면_…`, `발행한_뒤에_같은_파일을_올려도_…` |
| 같은 파일 동시 2건 | `같은_파일을_동시에_두_번_올려도_계획과_행은_한_세트만_저장된다` |
| 같은 `plan_id`, 다른 파일(순차·동시) | `같은_plan_id에_다른_파일을_…`, `같은_plan_id의_다른_파일이_동시에_…` |
| 행 저장 실패 → 전체 롤백(DB 제약 위반, 예외 주입) | `행_저장이_DB에서_실패하면_…`, `행_저장_중_예외가_나면_…` |
| 빈 값 | `빈_파일이나_행_없는_계획은_저장하지_않는다` |
| 빈 목록, 정렬, 두 `total` | `계획이_없으면_빈_목록과_total_0`, `목록은_최근_업로드가_위이고_…` |
