# 기준정보 관리 API (초안, T3-23 화면 · T3-24 서버)

## 감사 이력 조회 (T3-24)

`GET /api/audit-logs`: 로그인 세션의 ADMIN만 조회한다. 미로그인 `401 UNAUTHENTICATED`, OPERATOR `403 FORBIDDEN`. GET이므로 CSRF 헤더는 필요 없다.

성공 `200`:
```json
{"items":[{"actor_id":1,"occurred_at":"2026-11-17T10:15:30.123+09:00","action":"MASTER_DATA_IMPORT","target":"master-data","version":2}],"total":1}
```

- `actor_id`: 변경 요청의 인증된 세션 사용자 ID(`users.id`, 요청 본문에서 받지 않음). `occurred_at`: 버전 적용 시각의 KST 표기. `version`: 실제 저장된 적용 버전.
- Excel 실제 반영은 `MASTER_DATA_IMPORT`, 대상은 `master-data`. 행 삭제는 `MASTER_DATA_ROW_DELETE`, 대상은 `agvs/AGV-B04` 또는 `equipment/설비키`처럼 시트/행 키다. 현재 행 추가·수정 API는 없다.
- DB 모드에서 버전 하나가 감사 항목 하나다. `master_data_version.applied_by/applied_at/source/version`을 재사용하고 행 삭제의 행위·시트·키만 `master_data_audit_detail`에 같은 트랜잭션으로 저장한다. 별도 성공 로그를 중복 생성하지 않는다.
- dry-run, `changed:false`, 검증/저장 실패, 409 충돌, 롤백은 성공 이력에 추가되지 않는다. 초기 JSON 자동 적재(`FILE`, 수행자 없음)는 ADMIN 변경 목록에서 제외한다.
- 정렬: `applied_at DESC, version DESC`(같은 시각에도 순서 고정). 현재 페이지 매개변수 없이 전체 이력을 반환하며 `total`은 `items` 개수다.
- 비밀번호·토큰·파일 해시·Excel 원본·시트 데이터는 조회하지도 응답하지도 않는다.
- **메모리 모드는 영속 감사 조회를 지원하지 않는다.** ADMIN 조회는 `{"items":[],"total":0}`이며 Excel 반영 동작은 유지된다. 빈 목록은 이 모드에서 변경이 없었다는 증거가 아니다.
- DB 모드 표(`master_data_version`, `master_data_audit_detail`)는 Flyway `V7__create_master_data_version.sql`로 만든다(11/18 반영).
- 이번 API는 기준정보 변경만 연결한다. 계획 발행(T3-11), 권고 확인(T3-19), 재배정(T3-27), 사용자 변경 감사는 연결하지 않았다. 사용자 생성·활성 상태 변경 API는 존재하지만 역할 변경 API는 없다.

> **초안**입니다. 화면(T3-23, 성재원)은 이 문서로 가짜 모드를 먼저 만들고, 서버(T3-24, 조성원)는 구현하면서 바뀐 곳을 이 문서에 고칩니다.
> 바꾸는 사람은 PR에 "명세 변경"이라고 적어 서로 알 수 있게 합니다.
> 조회 API는 `docs/api/master-data.md`(이미 있음), Excel 내보내기는 interface.md §4를 따릅니다.

## 빈 기준정보로 시작 (T3-24 시연, 11/18)

시연 장면: 빈 공장 화면 → 관리 화면에서 Excel 업로드·적용 → 3D 공장이 나타남 → 서버를 다시 켜도 남음(DB 모드).

**설정:** `ontrack.master-data.start-empty` (환경 변수 `MASTER_DATA_START_EMPTY`, 기본 `false`).

| 모드 | `start-empty=true`일 때 |
| --- | --- |
| 메모리(`MASTER_DATA_LOAD_TO_DB=false`) | JSON 폴더를 읽지 않고 버전 0(빈 기준정보)으로 시작. 재시작하면 다시 버전 0 |
| DB, `master_data_version` 비었음 | JSON을 넣지 않고 버전 0으로 시작 |
| DB, 버전 있음 | 최신 버전을 쓴다(재시작해도 적용한 기준정보가 남음) |

`enabled=false`(시작 검사 끄기)는 따로 있는 설정이다. 이것도 빈 기준정보로 뜬다.

**빈 상태 응답**

- `GET /api/master-data/{sheet}`: 200 + 빈 `rows`. 모르는 시트는 그대로 404.
- `GET /api/master-data/snapshot`: `version: 0` (= 적용된 버전 없음).
- `POST /api/master-data/imports?dry_run=true`: `current_version: 0`. `If-Match: 0`으로 적용하면 버전 1. 같은 파일을 다시 올리면 버전 1 그대로 `changed:false`. 잘못된 파일은 400이고 버전 0·빈 조회 그대로.

**M8·M9 (기준정보 16개 시트가 모두 빌 때만)**

- M8: 설비·AGV·공정 0개로 뜬다. 들어오는 메시지는 모두 `UNKNOWN_ID`로 거부한다(예외 없음).
- M9: BF·차체 AGV가 없어 정지 권고를 판단하지 않는다. 1초 판정(진행 없음·정지 권고·검사 라인)을 아예 돌리지 않는다(T3-VVV).
- 로그: 미등록 동안 `UNKNOWN_ID` 거부는 메시지마다 WARN을 남기지 않는다. 처음 1줄 + 60초마다 요약 1줄, 등록되면 남은 건수 1줄(INFO). 거부 개수 집계는 그대로(T3-VVV).
- 화면: 미등록 동안 관제 store는 REST 목록·실시간 값을 넣지 않는다(DB에 옛 상태가 남아도 그리지 않음). 등록 알림 뒤 목록을 다시 받는다. 빈 상태 안내 문구는 기본으로 보이고, 화면 빌드 변수 `VITE_MASTER_EMPTY_NOTICE=false`면 숨긴다(시연 영상용, T3-VVV).
- 적용하면 M8·M9가 새 기준정보로 다시 읽는다(5장과 같은 재적재). 그 뒤 설비·AGV 메시지를 받는다.
- 일부 시트만 비면 빈 상태로 보지 않는다. 지금처럼 오류다(예: 라우팅만 비면 M8 시작 실패).

**운영 기준 기본값.** 운영 기준 시트에 행이 **하나도 없을 때만** 쓴다. 시트가 있는데 행이 빠지면 지금처럼 오류다. 값은 저장소 `docs/design/master-data/settings.json`의 11/18 값이다. 코드에서는 `EmptyMasterDataDefaults` 한곳에만 둔다(D-076).

| 항목 | 기본값 | 쓰는 곳 |
| --- | --- | --- |
| 통신 끊김 판정 시간 | 5초 | M8, M9 |
| 정격 택트 | 124초 | M9 |
| BF 버퍼 칸 수 | 2칸 | M9 |
| 정지 권고 주의 기준 | 124초 | M9 |
| 정지 권고 기준 | 0초 | M9 |
| 정지 권고 해제 기준 | 154초 | M9 |
| 정지 권고 판정 주기 | 1초 | M9 |
| 충전 진입 기준 | 20% | M9 |
| 검사 라인 대기 정지 기준·재가동 여유 | 없음(null) | M9. 시트 값도 "결정 필요" |

해제 유지 시간 10초는 시트가 아니라 `application.yml`(`ontrack.alert.clear-hold-seconds`)에서 받는다. 이 기능과 상관없다.

**제약**

- FMS·시뮬레이터는 기준정보 변경 알림을 받지 않는다. 자기 저장소 JSON(`docs/design/master-data/`)을 시작할 때 읽는다. 그래서 시연에서는 **그 JSON과 같은 내용의 Excel**을 올린다. 다르면 OnTrack과 FMS·시뮬레이터의 기준정보가 어긋난다.
- 시연 순서: OnTrack 시작(빈 공장) → 관리 화면에서 업로드·적용 → 시뮬레이터·FMS 시작.

## 1. 왜 필요한가
- 11/13 강사님 피드백: AGV·설비 추가·등록·삭제 관리 페이지가 필요하다.
- 지금 기준정보 원본은 `docs/design/master-data/*.json` 파일이다. 바꾸려면 시트 수정 → 변환 → 모든 프로그램 재시작이 필요하다.
- 기준정보는 OnTrack(M8·M9), FMS, 시뮬레이터, 화면이 모두 쓴다. 그래서 "저장"보다 **검증하고 모두에게 알리는 것**이 핵심이다.

## 2. 원칙
1. **버전 단위로 바꾼다.** 행 하나를 고쳐도 기준정보 전체의 새 버전을 만든다 → 전체 검증(`MasterDataValidator`: 참조, 중복, 값 범위) → 통과하면 적용. 실패하면 아무것도 바뀌지 않는다.
2. **화면 수정과 Excel 올리기는 같은 길**로 반영한다.
3. **적용하면 알린다**(5장). 받는 프로그램이 다시 읽는다.
4. **지우면 깨지는 것은 막는다**(4장).
5. ADMIN만 바꿀 수 있다. 모든 변경은 감사 로그에 남는다(interface.md §5 "기준정보 반영").

## 3. 엔드포인트
목록 응답은 interface.md §4의 `{"items":[...],"total":n}`. 오류는 §6 공통 형식.
행 필드 이름은 기준정보 JSON의 열 이름(snake_case) 그대로다.

| 메서드 | URL | 하는 일 | 권한 |
| --- | --- | --- | --- |
| GET | `/api/master-data/{sheet}` | 조회 (있음, `master-data.md`) | OPERATOR |
| GET | `/api/master-data/versions` | 버전 목록: `version`, `applied_at`, `applied_by`, `source`(`EDIT`/`IMPORT`/`FILE`), `summary` | ADMIN |
| POST | `/api/master-data/{sheet}/rows` | 행 추가. 본문 = 행 하나 | ADMIN |
| PATCH | `/api/master-data/{sheet}/rows/{id}` | 행 수정. 본문 = 바꿀 필드만. `{id}`는 시트의 키 열 값 | ADMIN |
| DELETE | `/api/master-data/{sheet}/rows/{id}` | 행 삭제 | ADMIN |
| POST | `/api/master-data/imports?dry_run=true` | Excel 검증만(반영·버전 증가·알림 없음). 3.5 | ADMIN |
| POST | `/api/master-data/imports` | Excel(내보내기와 같은 16개 시트) 통째로 반영. multipart, 필드 이름 `file`, `If-Match` 필수. 3.5 | ADMIN |
| GET | `/api/master-data/export` | Excel 내보내기 (있음, #23) | ADMIN |

**이번에 행 단위 수정을 여는 시트**(나머지는 Excel 올리기로만 바꾼다):

| sheet | 키 열 (`{id}`) | 화면 탭 |
| --- | --- | --- |
| `agvs` | `agv_id` | AGV |
| `equipment` | `equip_id` | 설비 |
| `routing` | `seq` | (공정, 11/20 이후 검토) |

### 3.1 추가 `POST /api/master-data/agvs/rows`
```json
{"agv_id":"AGV-B05","agv_kind":"차체","job":"BF → 셀 → 검사 차체 이송","home_station":"ST-WAIT-B1","charge_zone":"CH-B",
 "battery_low_pct":20,"battery_full_pct":80,"speed_empty_mps":1.2,"speed_loaded_mps":1.0,"max_load_kg":2000,
 "comm":"Wi-Fi, MQTT, VDA 5050","note":null}
```
성공 `201`:
```json
{"version":12,"applied_at":"2026-11-17T10:15:30+09:00","row":{"agv_id":"AGV-B05","agv_kind":"차체", "...": "..."}}
```

### 3.2 수정 `PATCH /api/master-data/equipment/rows/S2-EQ1`
```json
{"equip_name":"파티션 장착 갠트리 (2호기)","endpoint":"192.168.0.41:4840"}
```
성공 `200`: 3.1과 같은 모양(바뀐 뒤 행 전체).
키 열(`equip_id`)은 바꿀 수 없다 → `400 VALIDATION_ERROR`. 바꾸려면 새로 추가하고 옛 행을 지운다.

### 3.3 삭제 `DELETE /api/master-data/agvs/rows/AGV-B04` (T3-24 구현, 11/17)
지금 여는 시트: `equipment`(`{id}` = `equip_id`), `agvs`(`{id}` = `agv_id`). 본문 없음.

- ADMIN만. 로그인 세션 + CSRF(`X-XSRF-TOKEN`). 미인증 `401`(CSRF 토큰이 없으면 먼저 `403`), OPERATOR `403 FORBIDDEN`.
- 헤더 `If-Match: <지금 버전>` 필수. 형식은 3.5 반영과 같다(`12` 또는 `"12"`). 지금 버전은 버전 목록·검증 응답의 `current_version`·`/topic/master-data` 알림의 `version`으로 안다.
- 처리 순서(Excel 반영과 같은 길): 지금 버전 ≠ `If-Match` → `409` → 대상 행 없음 → `404` → 지금 버전 전체에서 그 행만 뺀 후보 → 삭제 보호(4장) → 후보 16개 시트 전체 검사(`MasterDataValidator`) → 저장소 버전 적용(3.5의 원자적 연산, 출처 `EDIT`) → 커밋 뒤 `/topic/master-data` 알림.
- 성공 `200`: `{"version":13,"applied_at":"2026-11-17T10:15:30.123+09:00"}`

| 상태 | code | 경우 | errors |
| --- | --- | --- | --- |
| 400 | `VALIDATION_ERROR` | `If-Match` 없음·형식 오류 | `[{"field":"If-Match","reason":"..."}]` |
| 400 | `VALIDATION_ERROR` | 행을 뺀 후보가 기준정보 검사에 실패 | `[{"sheet","row","field","reason"}]` |
| 401 / 403 | `UNAUTHENTICATED` / `FORBIDDEN` | 로그인 안 함 / OPERATOR·CSRF 없음 | `[]` |
| 404 | `NOT_FOUND` | 대상 행이 없음, 행 삭제를 열지 않은 시트(`zones` 등) | `[]` |
| 409 | `CONFLICT` | `If-Match`가 지금 버전과 다름. 같은 삭제를 두 번 보내도 두 번째는 이것 | `[]` |
| 409 | `CONFLICT` | 참조 중인 설비, 작업 중인 AGV (4장). `message`에 이유 | `[]` |

막히거나 실패하면 기준정보·버전·알림이 그대로다.

### 3.4 검증 실패 `400 VALIDATION_ERROR`
```json
{"status":400,"code":"VALIDATION_ERROR","message":"기준정보 검증에 실패했습니다",
 "errors":[{"field":"home_station","reason":"없는 스테이션 ST-WAIT-X"},{"field":"battery_low_pct","reason":"0~100 사이여야 합니다"}],
 "ts":"2026-11-17T10:15:30+09:00"}
```
`imports`는 행 번호까지 준다: `errors[{"sheet":"agvs","row":7,"field":"agv_id","reason":"중복"}]`.
(interface.md §6 표의 `MASTER_DATA_INVALID`는 쓰지 않는다. 기준정보 검증 실패는 이 문서대로 `VALIDATION_ERROR`다. T3-24)

### 3.5 Excel 검증·반영 `POST /api/master-data/imports` (T3-24 구현, 11/17)

FE 요청: `docs/api/BERequest_Master-data_Excel_API.md`. 화면은 **검증 → "지금 → 올린 값" 비교·2D 평면 → [적용]** 순서로 부른다.

공통
- ADMIN만. 로그인 세션 + CSRF(`X-XSRF-TOKEN`). 미인증 `401 UNAUTHENTICATED`(CSRF 토큰이 없으면 먼저 `403`), OPERATOR `403 FORBIDDEN`.
- 요청: `multipart/form-data`, 필드 이름 `file`, 내보내기(`GET /api/master-data/export`)와 같은 16개 시트·열 이름의 `.xlsx`.
- 검증과 반영은 **같은 파서·같은 검사기**(`MasterDataWorkbookParser` → `MasterDataValidator`)를 쓴다. 검증을 통과한 파일은 그 사이 버전이 바뀌지 않았다면 반영도 통과한다.
- 파일 읽기 규칙(기준정보 JSON 변환기 `xlsx2json.py`의 `clean()`과 같음):
  - 1행 = 열 이름, 2행부터 데이터. 시트는 이름(구역, 노드, …)으로, 열은 1행 이름으로 찾는다. 열 순서는 달라도 된다.
  - 숫자: 소수점 아래가 0이면 정수(`6.0` → `6`), 아니면 소수. 문자열: 앞뒤 공백 제거, 비면 `null`. 빈 칸 `null`.
  - 날짜·시각 서식 칸: 1 미만은 `"09:00:00"`, 아니면 `"2026-11-17T12:00:00"`. 수식은 저장된 계산 값.
  - 모든 칸이 빈 행은 건너뛴다. **오류의 `row`는 실제 Excel 행 번호**다(빈 행을 건너뛰어도 그대로).
  - 모르는 시트·모르는 열은 무시하고 `warnings`에 적는다. 16개 시트 중 없는 시트, 1행에 없는 열, 겹치는 열 이름, 수식 오류 칸(`#N/A` 등)은 `errors`다.

**검증 `POST /api/master-data/imports?dry_run=true`** — 읽기만 한다. DB 쓰기·버전 증가·감사 로그·MQTT·WebSocket 알림이 없다.

성공 `200` (규칙을 어겨도 `200` + `ok:false`. 결정 1)
```json
{
  "ok": false,
  "current_version": 1,
  "errors": [{"sheet": "agvs", "row": 2, "field": "home_station", "reason": "없는 값 ST-WAIT-X (stations.json에 없음)"}],
  "warnings": [{"sheet": "메모", "row": null, "field": null, "reason": "기준정보 시트가 아니라 무시합니다."}],
  "sheets": [
    {"sheet": "zones", "sheet_name": "구역",
     "columns": ["zone_id", "zone_name", "zone_type", "line_group", "seq", "cycle_sec", "actor", "stop_cause", "x", "y", "w", "h", "source", "note"],
     "rows": [{"zone_id": "IN", "zone_name": "...", "x": 1.5, "h": 10, "note": null}]},
    {"sheet": "nodes", "sheet_name": "노드", "columns": ["..."], "rows": ["..."]}
  ]
}
```
- `ok`: `errors`가 비었으면 `true`. 이때만 화면이 [적용]을 연다.
- `errors`·`warnings`: `{sheet, row, field, reason}`. `sheet` = 시트 키(`agvs`, 모르는 시트는 Excel 시트 이름 그대로), `row` = Excel 행 번호(1 = 열 이름 행, 시트 전체 오류면 `null`), `field` = 열 이름(없으면 `null`).
- `sheets`: 읽은 시트를 시트 순서(구역, 노드, 간선, 스테이션, 설비, 태그, AGV, 사양, 라우팅, 키트, 재고 기준, 공통 코드, 운영 기준, 투입 계획, 운반 구간, 구간 거리표)대로 **배열**로. 각 항목은 `GET /api/master-data/{sheet}`의 `sheet`·`sheet_name`·`rows`에 `columns`를 더한 모양이고, 열 이름·자료형은 기준정보 JSON과 같다. 구조가 틀린 시트(없는 열 등)는 빠진다. (FE 요청서의 객체 모양 대신 배열: 순서를 보장하고 조회 API와 같은 키를 쓴다)
- `current_version`: 검증한 시점의 버전. [적용] 때 `If-Match`로 보낸다. `0` = 기준정보 미적재, `1` = 서버 시작 때 읽은 JSON.

**반영 `POST /api/master-data/imports`** + 헤더 `If-Match: <current_version>`
- `If-Match` 형식: 숫자 그대로 `If-Match: 12`(따옴표 `"12"`도 받음). 없거나 숫자가 아니면 `400 VALIDATION_ERROR` `errors[{"field":"If-Match"}]`. `*`·`W/"12"`는 받지 않는다.
- 서버가 파일을 다시 읽고 16개 시트 전체를 검사한다. 검사를 통과했을 때만 저장소의 버전 적용 연산을 부른다(실패하면 저장소를 부르지 않는다).
- 버전 적용 규칙(저장소 `MasterDataVersionStore.apply`, 한 번의 원자적 연산. 메모리·DB·앞으로의 행 편집이 같은 규칙을 쓴다):
  1. 지금 버전 ≠ `If-Match` → `409`. 내용이 같아도, 미래 버전이어도 마찬가지다.
  2. 지금 버전 = `If-Match`이고 내용(16개 시트 행)도 같음 → 아무것도 쓰지 않고 기존 `version`·`applied_at`, `changed:false`.
  3. 지금 버전 = `If-Match`이고 내용이 다름 → 버전 + 1, `changed:true`, 커밋된 뒤에만 `/topic/master-data` 알림.
  - 버전 확인과 같은 내용 판정은 검사가 끝난 뒤 저장소 안에서 한 번에 한다. 검사 전에 읽은 버전으로 판정하지 않는다: 검사하는 사이 다른 반영이 먼저 되면, 옛 `If-Match`로 보낸 같은 내용 요청에 `changed:false`를 줄 수 있었다(T3-24에서 고침, `MasterDataImportConcurrencyTest`로 재현).
  - DB 모드는 `master_data_version` 표 쓰기 잠금 아래에서 최신 버전을 다시 읽고 판정한다(읽기는 막지 않는다). 부르는 쪽 트랜잭션 안에서만 쓸 수 있다.
- 성공 `200`:
```json
{"version": 2, "applied_at": "2026-11-17T10:15:30.123+09:00", "changed": true}
```
- `changed:false`: 올린 내용이 지금 기준정보와 같아 새 버전을 만들지 않았다(알림 없음). `version`·`applied_at`은 지금 것.
- 같은 요청을 두 번 보내면 두 번째는 버전이 이미 바뀌어 `409`다(두 번 반영되지 않는다). 화면은 다시 검증해 새 `current_version`을 받는다.

오류 (검증·반영 공통, 형식은 interface.md §6)

| 상태 | code | 경우 | errors |
| --- | --- | --- | --- |
| 400 | `VALIDATION_ERROR` | `file` 없음, 빈 파일, xlsx가 아님, 손상, 압축을 풀면 32 MiB 초과 (결정 1) | `[{"field":"file","reason":"..."}]` |
| 400 | `VALIDATION_ERROR` | 반영만: 기준정보 규칙 위반 (검증의 `errors`와 같은 목록) | `[{"sheet","row","field","reason"}]` |
| 400 | `VALIDATION_ERROR` | 반영만: `If-Match` 없음·형식 오류 | `[{"field":"If-Match","reason":"..."}]` |
| 401 / 403 | `UNAUTHENTICATED` / `FORBIDDEN` | 로그인 안 함 / OPERATOR·CSRF 없음 | `[]` |
| 409 | `CONFLICT` | 반영만: `If-Match`가 지금 버전과 다름(옛 버전·미래 버전 모두). `message`에 요청·지금 버전 | `[]` |
| 409 | `CONFLICT` | 반영만: 올린 파일이 참조 중인 설비·작업 중인 AGV를 지움 (4장 삭제 보호, 행 삭제와 같은 규칙) | `[]` |
| 413 | `PAYLOAD_TOO_LARGE` | 파일 5 MiB(5,242,880바이트) 초과 (결정 2) | `[]` |
| 415 | `VALIDATION_ERROR` | multipart가 아닌 요청 | `[]` |

검증 실패·충돌·읽기 실패에서는 기준정보와 버전이 그대로다.

업로드 제한 (결정 2): 파일 하나 **5 MiB(5,242,880바이트)**, 넘으면 `413 PAYLOAD_TOO_LARGE`. 서버 설정 `spring.servlet.multipart.max-file-size=5MB`(요청 전체 6 MiB). 기존 설정이 없어 Spring 기본값(파일 1 MiB)이었고, 투입 계획 CSV 업로드(`POST /api/plans`)도 같은 제한을 쓴다. 지금 내보내기 파일은 35,003바이트(압축 해제 234,193바이트, 11/17 테스트 내보내기 파일을 직접 측정)라 약 150배 여유가 있다. 화면은 올리기 전에 `file.size > 5242880`이면 보내지 않는다(아주 큰 파일은 서버가 응답 전에 연결을 끊을 수 있다).

**프론트 연동 변경점** (`frontend/src/api/masterAdmin.js`)
- 새 함수(예: `previewWorkbook(file)`): `POST /api/master-data/imports?dry_run=true`, `form`에 `file`. `200`이면 `ok`와 상관없이 결과를 그린다.
- `importWorkbook(file)` → `importWorkbook(file, { version })`: `If-Match: String(version)`을 붙인다(`ifMatchHeader` 재사용). 응답은 `{version, applied_at, changed}`이고 `row`는 없다.
- `409`면 "다른 사람이 먼저 바꿨습니다" → 다시 검증. `/topic/master-data`를 구독하면 다른 관리자의 반영도 바로 안다.

알림·남은 일
- WebSocket `/topic/master-data` `{"version":2,"applied_at":"...+09:00"}`: 반영 성공(`changed:true`) 뒤에만. 검증·실패·`changed:false`는 보내지 않는다.
- MQTT 알림(5장 안 A/B)은 아직 정하지 않아 보내지 않는다.
- 저장 위치는 서버 설정으로 정한다. 두 모드 모두 API·응답 형식은 같다.
  - **DB 모드**(`MASTER_DATA_LOAD_TO_DB=true`, T3-24): 버전마다 16개 시트 스냅샷을 `master_data_version`에 저장한다(반영자 `applied_by`, 시각 `applied_at`, 출처 `IMPORT`, 파일 SHA-256). **재시작해도 마지막 반영 버전을 유지**한다. 표가 비었을 때만 시작 JSON을 버전 1(`FILE`)로 넣는다. 버전 확인·같은 내용 판정·저장은 한 트랜잭션이고, 알림은 커밋 뒤에만 나간다. 표는 Flyway `V7__create_master_data_version.sql`(11/18 반영).
  - **메모리 모드**(기본, 표 반영 전): 재시작하면 시작 JSON(버전 1)으로 돌아간다.
- M8·M9는 시작할 때 기준정보를 읽으므로, 반영한 값은 서버를 다시 시작해야 M8·M9에 쓰인다(실시간 재적재는 남은 작업). 조회 API·내보내기·화면 알림에는 바로 반영된다.
- 감사 조회 API는 위 "감사 이력 조회"를 따른다. 감사 화면은 후속 화면 작업이다.
- 구간 거리표 자동 재계산(interface.md §4)은 하지 않는다. 올린 구간 거리표가 간선과 맞는지는 검사한다.

## 4. 막는 경우 `409 CONFLICT`
| 경우 | 이유 |
| --- | --- |
| 작업 중인 AGV 삭제 (AGV 상태의 `remaining_nodes > 0` 또는 FMS task 진행 중) | FMS 배차가 깨짐 |
| 다른 시트가 참조하는 설비 삭제 (스테이션 `equip_id`, 태그 `equip_id`) | 참조가 끊김. 먼저 참조하는 행을 고친다 |
| 이미 있는 키로 추가 | 중복 |
| 다른 사람이 먼저 바꿈 (`If-Match: <version>` 헤더가 현재 버전과 다름) | 덮어쓰기 방지. 화면은 다시 읽고 다시 시도 |

`409`의 `message`에 이유와 참조하는 곳을 쓴다(예: "ST-S2-N, Q-CV1 태그 3개가 S2-EQ1을 참조합니다").

### 4.1 삭제 보호 규칙 (T3-24 구현, `MasterDataDeletionGuard`)
행 삭제(3.3)와 Excel 반영(3.5)이 **같은 규칙**을 쓴다. Excel로 행을 빼거나 ID를 바꿔도(= 지우고 새로 추가) 우회할 수 없다.

- 비교: 지금 버전과 후보에서 `equip_id`·`agv_id` 집합을 비교해 **후보에서 없어진 ID**만 본다. 남아 있는 설비·AGV를 고치는 것은 막지 않는다.
- 설비: **후보**의 스테이션 `equip_id`, 태그 `equip_id`가 그 ID와 정확히 같은 행이 남아 있으면 막는다. 같은 Excel에서 참조하는 행도 함께 고쳤다면(스테이션 `equip_id`를 비움 등) 통과한다. 태그 시트의 묶음 표기(`S2~S4-EQ1/EQ2` 등, 검사기의 알려진 빈틈)는 실제 ID 참조가 아니라 보지 않는다.
  - `message` 예: `설비 S2-EQ1 삭제 불가: 스테이션 [ST-S2-N], 태그 0개가 참조합니다. 참조하는 행을 먼저 고치세요.` / `설비 Q-CV1 삭제 불가: 스테이션 없음, 태그 12개가 참조합니다. ...`
- AGV: OnTrack이 지금 받고 있는 상태로 판정한다(`TrackingService`).
  - 작업 중 = AGV state의 `remainingNodes > 0` **또는** 이 AGV에 배정된 끝나지 않은 FMS task가 있음.
  - 배정 = task의 `agv_id`가 이 AGV이거나, 그 task의 마지막 `fms/assignment`의 `agv_id`가 이 AGV. 끝나지 않음 = `COMPLETED`·`FAILED`·`CANCELLED`가 아님(`BLOCKED` 포함).
  - `orderId`만으로는 판정하지 않는다(작업이 끝나도 남는다). `remainingNodes`를 모르면(state 미수신·재시작 직후) task로만 판정한다.
  - 수집 기능이 꺼져 있으면(`ontrack.tracking.enabled=false`) 작업 중인 AGV가 없다고 본다.
  - `message` 예: `AGV AGV-B02 삭제 불가: 작업 중입니다(남은 노드 4, 진행 중 작업 T-77(BLOCKED)). 작업이 끝난 뒤 삭제하세요.`
- 막힌 ID가 여럿이면 `message`에 모두 이어 적는다.
- 순서: 행 삭제는 `If-Match` 확인 → `404` → 삭제 보호(`409`) → 전체 검사(`400`). Excel 반영은 파일 검사 → (`If-Match`가 지금 버전과 같을 때) 삭제 보호(`409`) → 검사 오류(`400`) → 저장소 버전 적용. 그래서 참조가 남은 설비를 Excel에서 지우면 검사기의 "없는 값" `400` 대신 이유가 분명한 `409`가 나간다.
- 검증(`dry_run=true`)은 AGV 작업 상태를 보지 않는다(작업 상태는 시시각각 바뀐다). 참조가 남은 설비 삭제는 검사기 오류(`없는 값 ... (equipment.json에 없음)`)로 `ok:false`가 된다.
- 한계: AGV 작업 판정과 버전 적용 사이에 새 task가 배정되는 경우는 막지 못한다(작업 상태는 버전 저장소 밖이다).

## 5. 변경 알림 (서버가 정하고 계약에 추가)
적용하면 MQTT로 알린다. 아래 두 안 중 T3-24에서 정하고 interface.md §2에 토픽을 추가한다.

| 안 | 토픽 | 받는 쪽 |
| --- | --- | --- |
| A (제안) | `ontrack/v1/master-data/snapshot` retained, 본문 `{msg_id, ts, version, sheets:{...16개 시트 행...}}` | FMS·시뮬레이터가 로그인 없이 받음. 새로 켜도 retained로 바로 받음 |
| B | `ontrack/v1/master-data/changed` retained, 본문 `{msg_id, ts, version}` → REST로 가져감 | 메시지는 작지만 FMS·시뮬레이터에 인증이 필요 |

적용 시점: 받는 쪽은 진행 중인 일(FMS task 등)은 옛 값으로 끝내고, 새 일부터 새 버전을 쓴다.
화면은 `/topic/master-data`(버전만)를 받으면 기준정보를 다시 조회하고 3D를 다시 그린다. (T3-24: WebSocket은 구현, MQTT는 A/B 결정 대기)

## 6. 화면 (T3-23)
- 주소 `/admin`, 탭: 기준정보(시트 보기, Excel 내보내기·올리기, 버전 목록) · AGV · 설비 · 사용자. ADMIN만 메뉴가 보인다.
- AGV·설비 탭: 표 → 추가·수정은 옆 패널 폼(필드는 시트 열), 삭제는 확인창. 저장하면 버전 번호와 함께 "적용됨" 표시.
- 검증 오류는 필드 옆에, 409는 이유를 그대로 보여 준다.
- 선택 목록: `agv_kind`(차체/부품), `home_station`·`charge_zone`(스테이션·구역 시트), `zone_id`(구역 시트), `equip_type`(기존 값들)

## 7. 남은 결정 (T3-24에서)
- 5장 A/B
- 삭제 대신 "사용 안 함" 열을 둘지
- `routing`(공정) 행 수정을 이번에 열지 (시연 범위상 Excel 올리기만 권장)
- 기준정보 DB 표: `docs/design/master-data-schema.sql` 기반 마이그레이션(변경안 → 사람 승인, AGENTS.md §10)
