# T3-VVV 기준정보 미등록으로 시작 (시연 영상용, 11/22)

> 브랜치 `feat/T3-VVV-start-empty` (origin/main 4a44cff, upstream 없음). main 병합은 발표(11/24) 뒤.

## 목표

처음엔 빈 관제 화면 → 관리 > 기준정보에서 Excel 올리기 → 공장이 나타남 → 재시작해도 등록 상태.

## 코드로 확인한 사실 (T3-24로 이미 있는 것)

| 요구 | 지금 상태 | 근거 |
| --- | --- | --- |
| 설정 켜짐 + DB 버전 없음 → 폴더 안 읽고 버전 0 | **있음** | `MASTER_DATA_START_EMPTY=true` + `MASTER_DATA_LOAD_TO_DB=true`, `MasterDataConfig.startFromDb` |
| 꺼짐(기본)이면 지금과 같음 | **있음** | 기본 `false` |
| 미등록 때 기준정보 API(시트 빈 rows, snapshot 0, imports 0→1) | **있음** | `MasterDataEmptyApiTest`, `MasterDataStartEmptyTest` |
| M8 빈 구조로 뜸, 메시지 `UNKNOWN_ID` 거부 | **있음** | `MasterDataTrackingProvider` 65행 |
| Excel 적용 → 버전 1 IMPORT, M8·M9 재적재, WebSocket `/topic/master-data` | **있음** | `MasterDataStartEmptyTest`, `MasterDataDbModeStartEmptyTest` |
| 재시작 → 등록 상태 | **있음** | `MasterDataDbModeStartEmptyTest` |
| 화면: 알림 받으면 300ms 묶어 다시 받아 그림 | **있음** | `stores/plant.js` `reloadMaster` |

환경 변수는 새로 만들지 않고 기존 `MASTER_DATA_START_EMPTY`를 쓴다(같은 뜻의 설정이 둘이 되지 않게).

## 빈틈 (이번에 고칠 것)

1. **거부 WARN이 메시지마다 쌓임.** `TrackingService.handle` 153행이 거부마다 WARN. 미등록이면 FMS·시뮬레이터가 켜지는 순간 초당 수십 줄.
   → 기준정보가 빈 동안의 `UNKNOWN_ID`만: 처음 1줄 WARN("기준정보 미등록: 모르는 ID 거부는 요약만") + 60초마다 1줄 요약(건수, 토픽 예시). 등록되면(reload) 남은 건수를 1줄 남기고 원래대로. 개수 집계(`rejected`)는 그대로.
2. **정지 권고 판정이 빈 기준정보로도 돈다.** `AlertService.evaluate`가 1초마다 진행 없음·정지 권고·검사 라인 판정을 부른다(BF가 null이라 결과는 없음, 그래도 돈다).
   → 기준정보가 비면(`AlertMasterData`에 BF·설비 없음) `evaluate` 첫 줄에서 바로 돌아간다. reload로 등록되면 다음 주기부터 판정.
3. **화면에 안내 문구가 나옴.** `ControlView`가 `masterEmpty`면 "기준정보가 없습니다" 안내를 띄움. 요구는 문구 없음.
   → Vite 환경 변수 `VITE_MASTER_EMPTY_NOTICE=false`일 때만 숨긴다. 없으면 지금처럼 보인다(기본 동작 같음).
4. **미등록인데 장비·AGV가 그려질 수 있음.** layout이 null이어도 `loadLists`·실시간 값이 `agvs/equipments/vehicles`를 채우면 3D에 그려진다(DB에 옛 상태가 남은 경우. 새 DB면 비어 있음).
   → store: `masterEmpty`면 REST 목록·실시간 값을 넣지 않는다. 알림으로 등록되면 `loadLists`를 다시 불러 채운다.

### 깨질 수 있지만 이번에 안 고치는 곳

- **M9 복구:** 빈 DB면 열린 경보 0건. 해당 없음.
- 재시작 복구 + 옛 실적 DB: 아래 "후속 이슈" 1번.
- 3D 바닥(빈 공장 바닥)은 지금도 `EMPTY_FACTORY`로 그린다. 레이아웃·장비·차량·AGV는 없음. 오버레이(서랍·KPI 틀)는 그대로 둔다.

## 바꿀 파일

- backend: `tracking/service/TrackingService.java`(요약 로그), `alert/service/AlertService.java`(판정 건너뜀), 필요하면 `AlertMasterData.isEmpty()`.
- frontend: `stores/plant.js`, `views/ControlView.vue`, `.env.example`(있으면 한 줄).
- docs: `docs/api/master-data-admin.md` "빈 기준정보로 시작" 절에 3줄(로그 요약, 판정 건너뜀, 화면 변수).
- 안 바꿈: 마이그레이션, 의존성, interface.md, compose.yml.

## 테스트 (실패 먼저)

- backend
  - `UnregisteredRejectLogTest`(새): 빈 기준정보 + 모르는 ID 100건 → WARN 1줄(요약 시작), 거부 100건. 기준정보 있음 → 지금처럼 건마다 WARN(꺼짐 = 같음).
  - `AlertServiceEmptyMasterTest`(새): 빈 기준정보 → `evaluate` 해도 판정 기록(`LineMarginRecorder` 호출) 0. 기준정보 있음 → 호출됨. reload로 등록 → 호출됨.
  - 기존 그대로 통과: `MasterDataStartEmptyTest`, `MasterDataDbModeStartEmptyTest`(켜짐+버전 없음, API, 적용, 알림, 재시작), 나머지 전체.
- frontend (vitest)
  - `plant` store: 빈 기준정보 → `agvs/equipments/vehicles` 비어 있음(REST가 값을 줘도). 알림 → 다시 받기 → layout 생기고 목록 채워짐.
  - `ControlView`: `VITE_MASTER_EMPTY_NOTICE=false` + 빈 → 안내 없음. 변수 없음 → 지금처럼 안내.
- 전체: `.\gradlew.bat test`(loadtest 측정이 안 도는지 먼저 확인), `npx vitest run`.

## 영상 환경

- DB `team3_loop4`(있으면 그대로, `team3_loop3` 안 건드림).
- backend(이 브랜치): `MASTER_DATA_LOAD_TO_DB=true`, `MASTER_DATA_START_EMPTY=true`, DB URL만 loop4.
- frontend(이 브랜치): vite 5173, `VITE_MASTER_EMPTY_NOTICE=false`.
- FMS·시뮬레이터: "FMS 켜" 전까지 안 켬.
- Excel: `C:\study\video\master-data-loop.xlsx` 이미 있음. 띄운 뒤 dry_run으로 통과 확인.

## 결정 (11/22, OK 뒤 "추천안으로 정해서 진행" 지시에 따라 정함)

| # | 결정 | 이유 |
| --- | --- | --- |
| D1 | 환경 변수는 기존 `MASTER_DATA_START_EMPTY`를 쓴다. 새 `ONTRACK_MASTER_DATA_START_EMPTY`는 만들지 않는다 | T3-24에 같은 뜻의 설정이 이미 있다. 둘이면 어느 것이 이기는지 헷갈린다 |
| D2 | 워크트리 시작점은 `origin/main` 4a44cff | 로컬 `main`(7c4de75)이 오래돼 T3-24·T3-109가 없다 |
| D3 | 안내 문구는 `VITE_MASTER_EMPTY_NOTICE=false`일 때만 숨김 | 사용자 지시. 기본 동작은 지금과 같게 |
| D4 | store 막기(미등록이면 목록·실시간 값 안 넣음)는 변수 없이 항상 | 사용자 지시. 기준정보가 빈 경우에만 영향이 있다 |
| D5 | 요약 로그 조건 = "기준정보가 비었고 거부 이유가 `UNKNOWN_ID`" | 설정값이 아니라 상태로 본다. `enabled=false`로 빈 기준정보가 된 경우도 같은 문제라 같이 요약한다. 기준정보가 있으면 지금과 같다(테스트로 확인) |
| D6 | 요약 주기 60초. 처음 1줄 WARN, 등록 때 남은 건수 1줄 INFO | 미등록 동안 초당 수십 줄을 막으면서도 "메시지가 오고 있다"는 알 수 있게 |
| D7 | 판정 건너뜀 조건 = `AlertMasterData.isEmpty()`(BF·메인 라인·설비·차체 AGV가 모두 없음) | M9는 이 값으로 판정한다. 하나라도 있으면 지금처럼 판정 |
| D8 | 새 테스트 기대값 60건 → 61건(통과 전에 고침) | 0초와 60초 양 끝을 포함하면 메시지 61건이 맞다. 구현이 아니라 테스트 계산 실수 |
| D9 | 기존 `MasterDataStartEmptyTest`에 추가: 적용하면 `/topic/master-data`가 버전 1로 한 번 나가고, 검증만 하거나 같은 파일을 두 번째 올리면 안 나간다 | 요청한 "알림이 나간다" 테스트가 빈 시작 경로에는 없었다. 검사를 더한 것이다(약하게 한 것 아님) |
| D10 | Excel 반영 → DB 버전 1 → 재시작 유지는 **같은 jar·같은 설정·임시 DB**(일회용 postgres:17 컨테이너, 확인 뒤 정리)로 확인. team3_loop4는 버전 0 그대로 둔다 | loop4에 미리 반영하면 영상 첫 장면(빈 화면)이 없어진다. 되돌리려면 DB 행을 지워야 해서(물어볼 일) 피했다 |
| D11 | 확인용 인스턴스는 다른 MQTT 주소, server no 9로 띄움 | 영상 브로커에 retained `master-data/changed`(버전 1)를 남기지 않고, client_id `ontrack-1` 충돌을 피하려고 |
| D13 | "FMS 켜"(16:12): FMS는 교통 제어 켬, 저널 끔. AGV 시뮬레이터는 `--handling-mode explicit`. 생산 시뮬레이터는 `--output mqtt`. 셋 다 `master-data-loop` 폴더 | 교통 제어 켬과 explicit는 11/22 리허설(run2) 조건과 같다. 저널을 켜면 Redis에 남은 리허설 기록을 읽을 수 있고, 지우는 것은 물어볼 일이라 껐다. 영상에는 필요 없다 |
| D12 | loop4 dry_run은 관리자 비밀번호를 몰라 직접 하지 못함. `C:\study\video\check-upload.py`(저장소 밖, 비밀번호는 입력받고 저장 안 함)를 둠 | 비밀번호를 지어내거나 `.env`를 읽지 않는다 |

## 후속 이슈 (기록만)

0. **(가장 먼저, 부하 측정 뒤) Excel을 반영해도 관제 화면이 저절로 안 바뀐다. F5를 눌러야 공장이 나온다.** 11/22 영상(loop5)에서 재현. 영상은 F5로 우회하고 편집으로 처리. 코드는 아직 안 바꿈.
   - 확인한 사실:
     - backend는 16:56:45에 "기준정보 반영: 버전 0 → 1"을 남기고 M8·M9를 다시 읽었다. 화면 알림 실패 로그(`MasterDataChangeNotifier`의 WARN)는 없다.
     - 화면 알림은 성공해도 로그가 없다. WebSocket 통계 로그는 30분마다라, 그때 브라우저 연결 수는 모른다.
     - 관리(`/admin`)로 가면 관제 화면이 내려가고(`plant.stop`), 돌아오면 다시 시작한다(keep-alive 없음). 그래서 "저절로 안 바뀜"은 관제 화면이 떠 있는 동안 알림을 못 받았거나 받고도 못 그린 경우다(가정: 관제·관리를 다른 탭으로 띄움).
     - `AdminView.vue` 157행: `if (isFakeMode()) plant.reloadMaster() // 서버 모드는 WebSocket 알림으로 다시 받는다`. 서버 모드는 같은 탭이라도 알림에만 기댄다.
   - 원인 후보(확인 순서):
     1. **구독:** 미등록(버전 0)으로 시작해도 `plant.start()`가 `connectRealtime`까지 가서 `/topic/master-data`를 구독하는지. `/ws`는 같은 출처만 받는다(`addEndpoint("/ws")`에 허용 출처 없음). vite 프록시는 Host를 안 바꾼다. 16:45에 vite "ws proxy error: ECONNRESET" 한 번(backend 교체 전).
     2. **reloadMaster 경로:** 알림 → `reloadMaster` → `fetchMasterAgain` → `loadMaster` → `fetchMasterSheets`가 새 snapshot 경로(`adbc6f7`)로 다시 받는지. 영상 직전에 HMR로 바뀐 모듈을 열린 탭이 제대로 쥐었는지.
     3. **store 막기 해제(D4):** 등록 알림 뒤 `masterEmpty`가 풀리고 `loadLists`가 다시 도는지(vitest는 통과. 실제 브라우저는 미확인).
     4. **알림 발송:** backend가 실제로 `/topic/master-data`를 보냈는지. 알림 성공 로그가 없어 모른다. 확인 방법: 임시 backend + STOMP 시험 클라이언트로 반영 → 프레임 수신 확인(`RealtimeWebSocketTest` 방식).
   - 테스트(실패 먼저): "미등록에서 시작해 알림을 받으면 F5 없이 공장을 그린다". store만이 아니라 `connectRealtime`의 구독까지 포함하고, 가능하면 backend STOMP 통합 시험으로 알림 발송도 확인한다.
   - loop5 기록(11/22): `master_data_version` 버전 1, IMPORT, 2026-11-22 16:56:44 KST. 관리자 `last_login_at` 16:56:19 KST(복사 직후 16:40:04에서 바뀜 = 로그인 성공).

2. **화면은 서버가 404로 주는 시트(kits, inventory_policy, production_plan, route_matrix, tags)를 저장소 사본(`frontend/src/api/fake/master-data`, 옛 지도)으로 채운다.** 단방향 지도에서는 `route_matrix`만 내용이 다르다. 화면에서는 관리 > 기준정보 탭의 시트 보기에만 쓰인다(3D·판정에는 안 씀, grep으로 확인). → `adbc6f7`에서 고침(서버 모드는 snapshot만 씀).

1. **버전 없음 + 옛 실적 DB로 재시작하면 복구가 실패할 수 있다(확인 안 함).** `start-empty`로 DB 버전이 없는데 `work_order_event`나 상태 표에 옛 행이 남아 있으면, `TrackingService.restore`가 빈 기준정보(라우팅 0개)로 차량 이벤트를 다시 적용한다. 예외로 시작이 멈출 수 있다. 설비·AGV 상태는 기준정보와 상관없이 메모리에 들어간다(화면은 D4로 막음). 고치는 방향(가정): 기준정보가 비면 복구를 건너뛰고 로그 1줄, 등록(reload) 뒤 복구. 테스트: 빈 기준정보 + 옛 실적 행 → 앱이 뜬다.

## 영상 뒤 할 일: 기본값을 DB·빈 시작으로 (별도 이슈로 뗄 수 있게 따로 커밋)

> 11/22 사용자 지시로 적어 둠. 아직 시작 안 함. 발표(11/24) 뒤, 이 브랜치와 따로 이슈·브랜치를 만들어도 된다.

**목표:** 설정 없이 켜면 빈 공장(버전 0) → Excel 반영 → DB 버전 1 → 재시작해도 유지. 기준정보 표(V7)가 없으면 분명한 오류로 시작을 멈춘다.

**바꿀 것**

1. 기본값 변경 (`application.yml`): `load-to-db: ${MASTER_DATA_LOAD_TO_DB:true}`, `start-empty: ${MASTER_DATA_START_EMPTY:true}`.
   - 표가 없을 때: `MasterDataConfig.startFromDb`가 이미 `IllegalStateException`("master_data_version 표를 읽을 수 없다… V7 확인")을 던진다. 메시지에 "Flyway 꺼짐(`spring.flyway.enabled=false`)이면 켠다"를 더하고, 기본값 이름이 바뀐 것을 반영한다. 시작 실패를 시험으로 고정한다.
2. 테스트·CI는 지금처럼: `backend/src/test/resources/application.properties`에 `ontrack.master-data.load-to-db=false`, `ontrack.master-data.start-empty=false`를 명시한다(JSON 메모리 모드, D-045 DB 없는 테스트 유지). DB 모드 시험(`MasterDataDbMode*`)은 지금처럼 `@DynamicPropertySource`로 켠다.
3. FMS: **지금 FMS는 OnTrack 기준정보 버전을 읽지 않는다.** 시작할 때 `fms.master-data-dir` 폴더 JSON만 읽는다(`FmsRuntime` 100행 `MasterDataLoader.load`). 그래서 "버전 0이면 기다리다가 버전이 생기면 받아서 시작"은 지금 없다(코드로 확인, 실행 확인은 안 함).
   - 고치는 방향(가정): FMS가 `GET /api/master-data/snapshot`을 읽고, 버전 0이면 오류 없이 기다리며 `ontrack/v1/master-data/changed`(retained)를 구독해 버전이 생기면 받아서 시작. 폴더 모드는 설정으로 남긴다. 크기가 커서 FMS 쪽 이슈를 따로 만드는 것을 권함.
4. `compose.yml`(변경안만, AGENTS §10): backend 서비스에 `MASTER_DATA_LOAD_TO_DB`, `MASTER_DATA_START_EMPTY` 환경 변수를 명시하고, `./docs/design/master-data` 마운트는 빈 시작이면 쓰지 않는다는 주석. `spring.flyway.enabled`가 켜져 있는지 확인.
5. `.github/workflows/ci.yml`(변경안만): 테스트 설정이 메모리 모드를 명시하면 바꿀 것 없음(가정). 바뀌면 PR에 적는다.
6. 문서: `docs/design/master-data-load.md` 5장 설정 표 기본값, `docs/guides/local-demo.md` 단방향 지도 절(지금은 "메모리 모드, `MASTER_DATA_LOAD_TO_DB=false`"로 적혀 있음 → DB·빈 시작 기본 + JSON 폴더로 시작하려면 두 값을 false), `docs/api/master-data-admin.md` "빈 기준정보로 시작" 표.

**테스트 (실패 먼저)**

- 기본값으로 켜면(설정 없음 + Testcontainers + Flyway): 빈 공장(버전 0) → Excel 반영 → `master_data_version` 버전 1 IMPORT → 컨텍스트 재시작 → 버전 1.
- 표가 없으면(Flyway 끔, 빈 DB) 시작 실패, 오류 메시지에 V7·Flyway 안내.
- 테스트 기본 설정(`application.properties`)에서는 지금처럼 JSON 메모리 모드로 뜬다.
- FMS(고치는 경우): 버전 0 → 오류 없이 대기, 변경 알림 → snapshot 받아 시작.

## 진행 상황

- [x] 워크트리, 코드 확인, 이 계획
- [x] OK 받기 (11/22)
- [x] backend 테스트 → 구현 (실패 5개 확인 → 통과)
- [x] frontend 테스트 → 구현 (실패 3개 확인 → 통과)
- [x] 전체 테스트: backend 1207개 실패 0·건너뜀 45, vitest 1343개 실패 0
- [x] docs(`master-data-admin.md`), 커밋
- [x] 영상 환경: backend 8080(team3_loop4, LOAD_TO_DB·START_EMPTY true, 버전 0), 화면 5173(server 모드, 안내 숨김)
- [x] xlsx = `docs/design/master-data-loop` JSON 16개 시트와 같음(xlsx2json로 비교). 임시 DB에서 dry_run ok → 반영 버전 1 IMPORT → 재시작해도 버전 1
- [x] 화면 Excel 올리기 고침: `importWorkbook`이 dry_run 없이, If-Match 없이 반영을 보내 400("If-Match 헤더에 검증 응답의 current_version…")이 났다 → dry_run → If-Match 반영 두 단계로 바꿈. vitest 1346개 통과, 떠 있는 vite(5173)에 반영 확인
- [ ] loop4 dry_run (관리자 비밀번호 필요, D12)
- [ ] 영상에서 반영한 뒤 loop4 `master_data_version` 버전 1 확인
