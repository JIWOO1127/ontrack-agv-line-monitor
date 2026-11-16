# 기준정보 시작 검사·DB 적재 (M7)

- 상태: **코드 구현 + 스키마는 제안** — `master_data_row` 테이블은 사람 리뷰 후 반영한다 (AGENTS.md §6, §10). 반영 전에는 검사만 켜져 있고 DB 적재는 꺼져 있다.
- 근거: 기능 명세서 v2 C04("없거나 틀리면 시스템을 시작하지 않음")·C05, `docs/design/interface.md`, `tools/master-data/`(변환기·참조 시험), 기준정보 JSON `docs/design/master-data/*.json`
- 조회(`GET /api/master-data/{sheet}`, M8용 `MasterDataProvider`): 9장
- 범위 밖(별도 작업): C04 엑셀 업로드, 3D 화면 변경
- 코드: `backend/src/main/java/com/sfaas3/team3/masterdata/`

## 1. 시작할 때 하는 일

```text
MasterDataConfig.masterDataReader() — 읽기 저장소 빈을 만들 때 (모든 ApplicationRunner보다 먼저)
  ├ enabled=false → 폴더를 보지 않고 빈 기준정보 (WARN 로그). 조회 API는 빈 rows, M8은 시작 실패 (9장 Q6)
  └ MasterDataStartupService.run(dir, loadToDb) → 검사를 통과한 MasterDataSet
      1. MasterDataFileReader   필수 파일 16개를 모두 읽고 파일 형식 검사
      2. MasterDataValidator    시트별 키 → 시트 사이 참조·값 검사 (오류를 모두 모음)
      3. 오류가 1건이라도 있으면 → 오류마다 ERROR 로그 1줄 → MasterDataInvalidException → 앱 시작 실패 (DB는 건드리지 않음)
      4. load-to-db=true 이면 MasterDataLoadService.load() — 별도 빈이라 @Transactional 프록시를 거친다, 한 트랜잭션 (4장)
  → 조회 저장소: load-to-db=true면 JdbcMasterDataStore(DB), false면 CheckedMasterDataReader(검사한 JSON을 메모리에)
```

예전에는 `MasterDataStartupRunner`(ApplicationRunner)였다. 빈 생성 시점으로 옮긴 이유: M8(T3-8의 `TrackingConfig`)은 빈을 만들 때
`MasterDataProvider.load()`를 부른다. ApplicationRunner는 모든 빈을 만든 뒤에 돌아서, M8이 검사·적재 전의 기준정보를 읽을 수 있었다.
지금은 기준정보를 읽는 빈이 모두 이 빈에 의존하므로 순서가 보장된다.

## 2. 필수 파일과 행 식별자

파일 16개가 모두 필수다. 근거: `xlsx2json.py`의 `SHEETS` 표(시트가 빠지면 변환이 멈춤)와 `test_master_data.py`(16개 모두 있고 행이 1개 이상). 시트 이름도 `SHEETS` 표와 같아야 한다.

| 파일 | 시트 | 행 식별자 (`row_key`) | 근거 |
|---|---|---|---|
| zones.json | 구역 | `zone_id` | 확정(test `test_ids_are_unique`) |
| nodes.json | 노드 | `node_id` | 확정 |
| edges.json | 간선 | {`from_node`, `to_node`} **순서 없음**, 정렬해서 `A\|B` | **제안**: ID 열이 없고 모두 양방향 |
| stations.json | 스테이션 | `station_id` | 확정 |
| equipment.json | 설비 | `equip_id` | 확정 |
| tags.json | 태그 | (`equip_id`, `item`) | **제안**: ID 열 없음 |
| agvs.json | AGV | `agv_id` | 확정 |
| specs.json | 사양 | `spec_code` | 확정 |
| routing.json | 라우팅 | `seq` | 확정(test `test_routing_seq_is_1_to_n`) |
| kits.json | 키트 | `kit_code` | 확정 |
| inventory_policy.json | 재고 기준 | (`zone_id`, `kit_code`) | **제안** |
| codes.json | 공통 코드 | (`code_group`, `code`) | 확정(test `test_codes_are_unique_within_group`). `code` 혼자는 겹친다(BLOCKED 등) |
| settings.json | 운영 기준 | `item` (한글 이름) | **제안**: 안정 키 열이 없음(D5) |
| production_plan.json | 투입 계획 | (`plan_id`, `seq`) | **제안**(interface §4 "seq는 겹치지 않아야 한다") |
| routes.json | 운반 구간 | `route_id` | 확정 |
| route_matrix.json | 구간 거리표 | (`from_station`, `to_station`) | **제안**: ID 열 없음 |

복합 키는 값을 `|`로 잇는다. 키 값은 빈칸이 아닌 문자열이거나 정수여야 한다.

## 3. 검사 규칙

**파일 형식** (`MasterDataFileReader`)

- 폴더가 없으면 오류 1건(폴더 절대 경로). 필수 파일이 없으면 파일마다 1건(행 없음)
- UTF-8, JSON 문법(오류에 줄·칸), 최상위가 `{"sheet","columns","rows"}` 정확히 이 셋
- `columns`는 겹치지 않는 문자열 배열, `rows`는 1행 이상, 각 행의 열 이름·순서가 `columns`와 같음
- 값은 문자열·숫자·null(불리언 허용)만. 배열·객체는 오류

**시트별** (`MasterDataValidator`)

- 시트 이름이 2장 표와 같음, 검사에 쓰는 열이 있음(`REQUIRED_COLUMNS`)
- 행 식별자가 비지 않고 겹치지 않음(겹치면 뒤 행에 "N행과 같음")

**시트 사이** — 16개 파일을 모두 읽고 필수 열이 있을 때만 한다. 원본은 `test_master_data.py`의 `ReferenceTest`이고, 규칙을 바꾸면 두 곳을 같이 고친다.

| 규칙 | 원본 |
|---|---|
| 스테이션 → 구역·노드·(있으면) 설비 | 확정 |
| 노드의 `station_id` ↔ 스테이션의 `node_id`가 서로 가리킴, 모든 스테이션이 노드에 연결 | 확정 |
| 간선 → 노드, 간선과 양 끝 노드의 통로망(`network`)이 같음, `length_m` 숫자 > 0 | 확정 |
| 구간 거리표 → 스테이션, `node_path`(`→`로 구분)의 처음·끝이 스테이션 노드이고 모든 구간이 간선 | 확정 |
| 설비 → 구역, 태그 → 설비, 운반 구간 → 스테이션, 라우팅 → 구역, 사양 셀 → 구역 | 확정(빈틈 목록 있음, 아래) |
| AGV → 대기 스테이션·충전 구역, `battery_low_pct` < `battery_full_pct` | 확정 |
| 사양 `ratio` 합 = 1 (±1e-6) | 확정 |
| 키트 → 사양, 재고 → 구역·키트, `reorder_point` ≤ `init_stock` ≤ `max_stock` | 확정 |
| 투입 계획 → 사양, `qty` 정수 ≥ 1 | 확정(정수는 interface §4) |
| 라우팅 `has_start_time` ∈ {예, 아니오}, `has_result` ∈ {예 (OK/NG), 아니오} | **제안**: M8이 읽는 값(T3-8 D-020) |
| 운영 기준 "통신 끊김 판정 시간" 행이 있고 `value` 숫자 > 0, `unit` = 초 | **제안**: M8이 쓰는 값(D-032) |

**알려진 빈틈(KNOWN_GAPS)**: `test_master_data.py`와 같은 목록(`Q-CV1:Q1~Q3`, 태그의 범위 표기 7종, `R-C01`·`R-C02`, 라우팅 `사양 시트의 셀 (S1~S4)`, 사양 `CHASSIS`)은 통과시키고, 목록에 없는 새 빈틈은 오류다. 시트를 고쳐 빈틈이 없어지는 것은 오류로 보지 않는다(Python 시험은 이 경우에도 실패해서 목록을 고치게 한다).

**오류 로그 형식** (오류 1건 = ERROR 1줄, 알 수 있는 위치까지만)

```text
기준정보 오류: edges.json [간선] 20행 (V0|D_NOWHERE) to_node: 없는 값 D_NOWHERE (nodes.json에 없음)
기준정보 오류: nodes.json: 필수 파일이 없다: /app/master-data/nodes.json
기준정보 오류: zones.json: JSON 형식이 틀렸다 (4줄 1칸): Unexpected end-of-input ...
```

`N행`은 JSON `rows` 안의 순서(1부터)다. 변환기가 빈 줄을 건너뛰므로 엑셀 행 번호와 다를 수 있다(빈 줄이 없으면 엑셀 행 = N + 1).

## 4. DB 적재

**저장 구조 (제안)**: `docs/design/master-data-schema.sql` — 테이블 `master_data_row` 1개. 행마다 `sheet_file`, `sheet_name`, `row_key`, `row_no`, `data jsonb`(행 전체), `loaded_at`. 대리키 `id` + 자연키 `UNIQUE (sheet_file, row_key)`, `UNIQUE (sheet_file, row_no)`.

**적재 정책** (`MasterDataLoadService.load`, `@Transactional` 한 번):

1. DB의 행을 모두 읽어 JSON과 비교한다.
2. 같은 키·같은 값·같은 순서 → 그대로 둔다. DB에 없는 키 → 넣을 목록.
3. 같은 키인데 값이나 순서가 다르거나 DB에만 있는 키가 있으면 → **아무것도 쓰지 않고** `MasterDataConflictException`으로 시작 실패. 덮어쓰기·삭제 정책이 정해지지 않았기 때문이다(D2).
4. 넣을 행을 시트 순서대로 `INSERT ... ON CONFLICT (sheet_file, row_key) DO NOTHING`으로 넣는다. 중간에 실패하면 이번 실행에서 넣은 행은 모두 롤백되고 시작이 실패한다.

결과: 같은 JSON으로 몇 번 다시 시작해도 행 수·키·`id`가 같다(일회용 DB 시험으로 확인, 7장).

## 5. 파일 위치와 설정

| 설정 (`application.yml`) | 환경 변수 | 기본값 | 뜻 |
|---|---|---|---|
| `ontrack.master-data.enabled` | `MASTER_DATA_ENABLED` | `true` | 끄면 검사·적재를 건너뛰고 WARN 로그만 남긴다. 기준정보가 빈 상태로 뜬다(조회 API는 빈 `rows`, M8은 시작 실패, 9장 Q6) |
| `ontrack.master-data.dir` | `MASTER_DATA_DIR` | `../docs/design/master-data` | JSON 폴더. **상대 경로는 프로세스 작업 폴더 기준** |
| `ontrack.master-data.load-to-db` | `MASTER_DATA_LOAD_TO_DB` | `false` | `master_data_row` 테이블 반영 전에는 false |

| 실행 방법 | 작업 폴더 | 필요한 설정 |
|---|---|---|
| `cd backend && ./gradlew bootRun` / `./gradlew test` | `backend/` | 없음(기본값이 맞음) |
| IntelliJ 실행 구성 | 구성마다 다름(저장소 루트면 기본값이 틀림) | Working directory를 `backend`로 하거나 `MASTER_DATA_DIR=<저장소>/docs/design/master-data` |
| Docker (`compose.yml` backend, `compose.test.yml` test-backend) | `/app` → 기본값은 `/docs/design/master-data`(없음) | **지금은 시작 실패.** 아래 compose 변경안 필요 |

이미지 빌드 범위가 `./backend`라서 `docs/`가 이미지에 들어가지 않는다. 사람 리뷰 대상(AGENTS.md §10)이라 compose 파일은 고치지 않았다. **변경안**:

```yaml
# compose.yml 의 backend, compose.test.yml 의 test-backend 에 추가
    environment:
      MASTER_DATA_DIR: /app/master-data
    volumes:
      - ./docs/design/master-data:/app/master-data:ro
```

`compose.test.yml`의 `it` 서비스로 이 통합 시험을 돌리려면 `./docs/design:/workspace/docs/design:ro` 마운트와 `--tests` 목록에 `*MasterDataPostgresIntegrationTest`를 더한다(7장의 명령은 파일을 고치지 않고 `-v`로 같은 일을 한다).

## 6. 반영 전 선행 작업 (사람)

1. **스키마 반영 방법 결정·반영:** ADR-0007은 Flyway를 채택했지만 `build.gradle`에 Flyway 의존성이 없고 `db/migration/` 폴더도 없다(users도 아직 변경안). Flyway를 넣을지, users처럼 SQL을 손으로 적용할지 정한 뒤 `master-data-schema.sql`을 반영한다.
2. **Docker 마운트:** 5장의 compose 변경안을 반영한다. 반영 전 Docker 실행은 `MASTER_DATA_DIR`·마운트를 직접 주거나 `MASTER_DATA_ENABLED=false`로 띄운다.
3. **적재 켜기:** 테이블이 있는 환경에서만 `MASTER_DATA_LOAD_TO_DB=true`.
4. **D1~D7 결정**(아래).

## 7. 결정 필요

| # | 항목 | 지금 동작 | 선택지 |
|---|---|---|---|
| D1 | 저장 구조 | 한 테이블 + `jsonb` 행(제안) | 그대로 / 시트별 정규 테이블(GET API·M8 조회 형태가 정해진 뒤) |
| D2 | **DB 값이 JSON과 다를 때** | 쓰지 않고 시작 실패 | JSON으로 덮어쓰기(삭제 포함) / 시작 실패 유지 / 버전 테이블로 새 판 적재. C04 업로드가 DB를 바꾸면 "원본이 JSON인가 DB인가"도 같이 정한다 |
| D3 | 제안 키 7개(2장 **제안**) | 제안 키로 중복 검사 | 확정 / 시트에 ID 열 추가(간선 `edge_id`는 VDA `edgeId`에도 필요) |
| D4 | Docker에서 파일 공급 | 마운트 변경안 | 마운트 / 빌드 때 이미지에 복사(빌드 범위·`build.gradle` 변경 필요) |
| D5 | 운영 기준 키 | 한글 `item`으로 찾음 | `key` 열 추가 |
| D6 | KNOWN_GAPS | 목록 안은 통과 | 시트를 정리하고 목록을 비움 |
| D7 | 오류 행 번호 | JSON `rows` 순서 | 변환기가 엑셀 행 번호를 JSON에 남기도록 |

## 8. 확인 방법

```bash
# 단위 시험 (JDK 21)
cd backend && ./gradlew test --tests 'com.sfaas3.team3.masterdata.*'

# JDK 21이 없으면 저장소 루트에서 일회용 컨테이너로 (compose 파일은 그대로, Git Bash면 MSYS_NO_PATHCONV=1)
docker compose -f compose.test.yml run --rm --no-deps -e T3_IT_DB_URL= \
  -v "$PWD/docs/design:/workspace/docs/design:ro" it sh -c "./gradlew --no-daemon test --tests 'com.sfaas3.team3.masterdata.*'"

# 일회용 PostgreSQL 17(tmpfs) 통합 시험: 첫 적재·재시작·두 번째 시트 실패 롤백·충돌
docker compose -f compose.test.yml run --rm \
  -v "$PWD/docs/design:/workspace/docs/design:ro" it sh -c "./gradlew --no-daemon test --rerun --tests '*MasterDataPostgresIntegrationTest'"
```

## 9. 조회: REST와 M8 (C05)

### 9.1 구조

```text
MasterDataController  GET /api/master-data/{sheet}          ┐
                                                              ├→ MasterDataQueryService → MasterDataReader
MasterDataTrackingProvider  (tracking.service.MasterDataProvider) ┘      (1장의 조회 저장소 하나: DB 또는 검사한 JSON)
```

- REST와 M8은 같은 서비스(`MasterDataQueryService`)와 같은 저장소로 읽는다. M8은 HTTP 없이 Java 인터페이스로 부른다.
- `MasterDataProvider`는 T3-8 브랜치(`feat/T3-8-step3-mqtt-db`, 머지 전)와 **같은 파일**(git blob `040831d`)이다. 두 브랜치를 합쳐도 충돌하지 않는다.
- `MasterDataTrackingProvider`는 `@Primary`다. T3-8을 합치면 `TrackingConfig`의 임시 빈 `JsonMasterDataProvider`가 남아도 이것이 주입된다. 합칠 때 임시 빈은 지운다(D-042 "M7이 생기면 이 빈만 바꾼다").
- 시험에서는 `MasterDataReader`를 가짜(`FakeMasterDataReader`)로 바꾼다.

### 9.2 REST: `GET /api/master-data/{sheet}`

| 요청 | 응답 |
| --- | --- |
| 허용 시트, 기준정보 적재됨 | `200 {"sheet","sheet_name","rows":[…]}`. 행은 시트 순서, 열 이름은 시트 그대로, 빈 칸은 `null` |
| 허용 시트, 적재 안 됨(`enabled=false`, DB 표가 빔) | `200`, `rows: []` (화면 설계서 3.1 "빈 상태") |
| 모르는 시트, 허용 목록 밖 시트(`kits` 등), `zones.json`·`ZONES` | `404 NOT_FOUND` "지원하지 않는 기준정보 시트입니다." (입력값은 응답에 넣지 않음) |
| 로그인 안 함 | `401 UNAUTHENTICATED` |
| OPERATOR·ADMIN | 둘 다 조회 가능 (§5: OPERATOR 이상) |
| `POST /api/master-data/imports` | OPERATOR `403 FORBIDDEN`, ADMIN은 권한을 통과해 `405 METHOD_NOT_ALLOWED`(업로드 미구현, GET 전용 경로와 겹침) |

허용 시트(11개)는 `zones`, `stations`, `nodes`, `edges`, `routes`, `equipment`, `agvs`, `specs`, `codes`, `routing`, `settings`다. 프론트는 공정 순서와 운영 기준에 `routing`과 `settings`를 사용한다.

3D 대표 요청·응답 (실제 앱, `load-to-db=true`, 일회용 PostgreSQL 17, 2026-11-16):

```http
GET /api/master-data/zones
Cookie: JSESSIONID=…   (OPERATOR 로그인 세션)

200 application/json
{"sheet":"zones","sheet_name":"구역","rows":[
  {"zone_id":"IN","zone_name":"차체 투입 (바디번호 등록)","zone_type":"입출", … ,"x":2.9,"y":17.1,"w":10,"h":8.6, …},
  {"zone_id":"M1","zone_name":"도어 탈거","zone_type":"컨베이어","line_group":"트림","seq":2,"cycle_sec":124,
   "actor":"로봇","stop_cause":"설비","x":16.4,"y":16.4,"w":17.2,"h":10,"source":"보도","note":"정격 124초 기준 …"},
  … 19행]}
```

DB에서 읽으면 행 안의 열 순서가 jsonb 순서(`h, w, x, y, …`)로 바뀐다. 값은 같다(통합 시험이 원본 JSON과 비교).

### 9.3 M8 매핑 (`MasterDataTrackingProvider.load()`)

| M8 `MasterData` | 시트·열 | 규칙 |
| --- | --- | --- |
| `equipIds` | 설비 `equip_id` | 23개 |
| `zoneIds` | 라우팅 `zone_id` | 라우팅에서 `BF`까지(IN, M1~M5, BF). `line/{zone_id}/status`를 보내는 구역(계약 2장, T3-8 D-033) |
| `agvIds` | AGV `agv_id` | 행을 더하면 늘어난다 |
| `specCodes` | 사양 `spec_code` | |
| `steps` | 라우팅 `seq`, `zone_id`, `has_start_time`, `has_result` | `seq` 순서(같은 seq는 ID 순서, D-031). 셀 행(`사양 시트의 셀 (S1~S4)`)은 사양 `default_cell`·`overflow_cell` 중 구역 `zone_type`이 `셀`인 구역(S1~S4)으로 펼침. 시작·판정 = 값이 `예`로 시작 |
| `commLostAfter` | 운영 기준 item `통신 끊김 판정 시간`의 `value`, `unit` | `unit`이 `초`가 아니거나 값이 0 이하·숫자가 아니면 시작 실패. 소수 초는 밀리초까지(2.5 → 2500ms) |

- 기준정보가 적재되지 않았으면(라우팅·설비 시트가 빔) 빈 목록 대신 `IllegalStateException`("기준정보가 적재되지 않았다")으로 멈춘다. 빈 목록이면 M8이 모든 메시지를 "없는 ID"로 거부하기 때문이다.
- 규칙은 T3-8 D-042(`JsonMasterDataProvider`)와 같고, 시험 기대값은 손으로 적은 `TestMasterData.basic()`(D-033)이다.

M8 호출 예시 (T3-8 `TrackingConfig`를 합친 뒤. 지금 브랜치에는 `TrackingConfig`가 없다):

```java
@Bean
TrackingService trackingService(MasterDataProvider masterDataProvider, /* … */) {
    // MasterDataTrackingProvider(@Primary)가 주입된다. 이 빈은 기준정보 검사·적재가 끝난 뒤 만들어진다(1장)
    return new TrackingService(masterDataProvider.load(), Clock.systemUTC(), /* … */);
}
```

### 9.4 확정이 필요한 것 (임의로 정하지 않고 지금 값으로 둔 것)

| # | 항목 | 지금 | 영향 | 정할 사람·근거 |
| --- | --- | --- | --- | --- |
| Q1 | 허용 시트 목록 | 11개(9.2) | 3D 차량 카드와 운영 기준을 위해 `routing`, `settings` 추가 | 계약(interface.md §4) |
| Q2 | 응답 모양 | `{sheet, sheet_name, rows}`. `columns`·버전 없음 | 3D가 열 순서를 쓰면 `columns` 필요. DB 모드는 열 순서가 바뀜 | 계약, T3-12 |
| Q3 | 모르는 시트 = `404 NOT_FOUND` | 계약의 NOT_FOUND 설명은 "없는 설비·AGV·task·계획"이라 시트가 없다 | 오류 코드 표(§6) | 계약 |
| Q4 | 적재 전 = `200` + 빈 `rows` | 화면 설계서 3.1 "빈 상태"에 맞춤. 계약에는 없다 | 3D 빈 바닥 표시 | 계약, 화면 설계서 |
| Q5 | ADMIN의 `POST /imports` = `405` | 업로드(C04) 구현 전 동작. `405`는 계약 §6 표에 없다(코드는 T3-6에 있음) | C04 구현 때 사라짐 | C04 |
| Q6 | `enabled=false` | 조회는 빈 상태로 뜨고, M8은 시작 실패 | M8을 켠 환경에서는 끌 수 없다. 플래그를 없앨지 | M7·M8 |
| Q7 | M8 매핑 규칙 | T3-8 D-042(머지 전, "서지우 지시"). 라인 구역 = "BF까지", 셀 펼침, `예`로 시작 | 공정 순서·판정 | T3-8 리뷰 |
| Q8 | 운영 기준 키 | 한글 item `통신 끊김 판정 시간`으로 찾음(7장 D5) | 시트에서 이름을 바꾸면 M8 시작 실패 | 시트 담당 |
| Q9 | **3D 좌표** | 시트 값 그대로 전달. 해석은 화면 몫 | 목업(`layout.js`)과 시트 좌표가 다르다: M1 시트 `y=16.4, h=10` / 목업 `y=1.4, d=14.3`. 공장 크기(목업 125×62), 구역 높이(`zone_type`별), 구역 안 설비 배치(목업 `slot`)는 시트에 없다. 충전 구역 ID도 시트 `CH-A`·`CH-B`, 목업 `CHA`·`CHB` | T3-12(성재원)·화면 설계서 3.1 |
| Q10 | 간선 ID | 없음(`from_node`, `to_node`) | VDA 5050 `edgeId`(계약 3.9) | 7장 D3 |
