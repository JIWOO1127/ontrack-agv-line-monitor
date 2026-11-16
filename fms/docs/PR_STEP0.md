# PR 설명 초안 — T3-10 AGV 배차 서버(FMS) `fms/` 추가

> 초안이다. 아직 커밋·푸시·PR 을 만들지 않았다.
> AGENTS.md 와 `.github/` 는 사람이 확인하고 고치는 파일이라(§10) 이 PR 에서 **직접 바꾸지 않고 변경안만** 적는다. 루트 `compose.yml` 도 건드리지 않는다.

## 이 PR 이 하는 일
- 루트에 `fms/`(별도 Gradle 프로젝트, 패키지 `com.sfaas3.team3.fms`)를 **추가**한다. 기존 팀 파일은 수정하지 않는다.
- 투입 계획 → 차체 운반 task → 가장 가까운 쉬는 AGV 에 VDA 5050 order → `fms/task`·`fms/assignment` 발행.
- 기준정보는 `docs/design/master-data/` 를, 테스트 예시 메시지는 `docs/design/fixtures/` 를 **그대로 읽는다**(복사본 없음).

## 변경안 1 — AGENTS.md (직접 수정하지 않음)
§4 저장소 구조에 한 줄:
```
fms/         Spring Boot (AGV 배차 서버, 별도 실행)
```
§3 자주 쓰는 명령에 한 줄:
```
cd fms && ./gradlew test                          # FMS 테스트 (Windows: .\gradlew.bat test)
```

## 변경안 2 — CI (`.github/workflows/ci.yml`, 직접 수정하지 않음)
`jobs:` 아래에 작업 하나(팀 CI 와 같은 Java 21):
```yaml
  fms:
    runs-on: ubuntu-latest
    defaults:
      run:
        working-directory: fms
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: '21'
          cache: gradle
      - run: chmod +x gradlew && ./gradlew --no-daemon test
```
- `fms` 테스트는 임베디드 브로커(Moquette)를 쓰므로 Docker 가 필요 없다. `MosquittoE2ETest` 는 환경변수가 없으면 건너뛴다.
- docker 잡이 `fms` 이미지를 빌드할지는 팀 결정(지금 `docker compose --profile app build` 는 `fms` 를 빌드하지 않는다).
- `fms/gradlew` 실행 권한: 커밋할 때 `git update-index --chmod=+x fms/gradlew`.

## 변경안 3 — 정리
- `docs/plan/T3-10.md` 는 머리말에 "PR 이 머지되면 지운다(AGENTS.md §13)"고 되어 있다. 이 PR 에서 지울지 팀이 정한다.

## Docker 파일 (루트 compose 와 분리)
- `fms/compose.fms.yml` 은 `name: fms` 의 **별도 프로젝트**다. 루트 `compose.yml`(DB + 브로커 1883)과 컨테이너·네트워크·포트가 겹치지 않는다(브로커는 호스트 `1884`).
- `fms/Dockerfile` 은 `bootJar` 로 이미지를 만들고 기준정보는 마운트로 받는다.

## 확인 방법
```
cd fms && ./gradlew test            # JDK 21. JDK 17 만 있으면 -PjavaRelease=17
```
- 구조: `com.sfaas3.team3.fms.{masterdata,route,cell,task,fleet,dispatch,mqtt}`(기능별, 순수 Java 는 `domain`, 외부 연동은 `adapter`). 순수 Java 규칙은 `ArchitectureTest` 가 import 를 검사해 강제한다.
- 실제 Mosquitto 2.0.22 + 컨테이너 FMS 로 계획→배차→order→상태 전이→완료를 확인했다(가짜 DAS·OnTrack·AGV). 자세한 범위와 **미검증 항목**은 `README.md`, `docs/ASSUMPTIONS.md`.
- **최신 검증 결과 (11/16, 최신 코드 `8ff8426`, 실제 실행)**
  - **JDK 21.0.13 `./gradlew test`**: 128개 중 통과 126, 실패 0, 건너뜀 2(`FMS_E2E_MQTT_URL` 없을 때의 `MosquittoE2ETest` 2개). 브로커는 임베디드 Moquette 다.
  - **`compose.fms.yml` 실행**: 최신 코드로 다시 빌드·기동(`docker compose -f compose.fms.yml up -d --build`)해 PASS.
  - **최신 이미지 + Mosquitto 2.0.22 의 `MosquittoE2ETest` 2개**(CARGO 2구간, CHASSIS·CARGO 혼합): 2개 PASS, 실패·건너뜀 0 (`FMS_E2E_MQTT_URL=tcp://localhost:1884`, 가짜 AGV·DAS·OnTrack).
- **여전히 NOT_TESTED (PR 에 그대로 적는다)**
  - **실제 AGV 시뮬레이터 연동**: 하지 않았다. 연동 질문과 시나리오는 `docs/AGV_INTEGRATION.md`.
  - **팀 CI**: 기존 CI 에 `fms` 잡이 없고, 이 브랜치의 CI 결과는 확인하지 못했다.
  - Docker 컨테이너 개별 task 예외 주입(주입 방법이 없음. 단위 테스트가 검증).
- **과거 기록 (작성 당시의 상태. 위 최신 결과로 해소된 항목은 "해소"로 표시)**
  - **Java 21 로 실행한 테스트** — *작성 당시*: 이 PC 에는 JDK 17 만 있어 `-PjavaRelease=17` 로만 돌렸다(127개 중 건너뜀 2개, 실패 0 — 건너뜀은 환경변수 없을 때의 E2E 2개). `build.gradle` 기본값과 팀 CI 는 Java 21 이다. → **해소**(위 JDK 21 결과).
  - **`compose.fms.yml` 실행** — *작성 당시*: 팀 저장소에서 이 파일로 `up` 한 적이 없다(같은 내용의 원본 `compose.yml` 은 실행해 봤다). → **해소**(위 `compose.fms.yml` 실행).
  - **수정(CHASSIS) 이후 이미지의 Docker E2E** — *작성 당시*: 환경 문제로 실행하지 못했다 → NOT_TESTED. 아래 Docker 안정성 표는 수정 **이전** 이미지 기준. 혼합 시나리오(CHASSIS+CARGO)는 같은 JVM 하니스(임베디드 브로커 + 실제 `FmsRuntime`)로만 통과를 확인했다. → 혼합 시나리오의 Docker 실행은 **해소**(위 최신 이미지 E2E). 아래 표의 재시작·SIGTERM 항목은 **최신 이미지로 다시 하지 않았다**.
  - (Docker 안정성 결과는 아래 표)

## Docker 안정성 검증 결과 (과거 기록: 11/16, CHASSIS 수정 **이전** 이미지, 원본 `compose.yml` 로 실행 — `compose.fms.yml` 아님)
컨테이너 `fms-fms-1` + Mosquitto 2.0.22(`fms-mqtt-1`, 호스트 1884). 가짜 DAS·OnTrack·AGV 로 확인했다. **실제 AGV 시뮬레이터는 아니다.**

| 항목 | 결과 | 근거 |
|---|---|---|
| 계획 → 배차 → order → 상태 전이 → 완료(2구간) | PASS | `MosquittoE2ETest`: `PLANNED→ASSIGNED→TO_PICKUP→LOADING→TO_DROPOFF→UNLOADING→COMPLETED`, `eta_s` 113·68, `from/to_station=ST-…` |
| 중복 `msg_id` | PASS | 같은 STEP 두 번 → order 1건 |
| 브로커 재시작 후 자동 재연결·구독 복구·메시지 처리 | PASS | `docker compose restart mqtt` 로그 `MQTT connection lost`. 재시작된 브로커(가동 341초)에 접속 1·구독 6(FMS), 이어서 E2E 통과 |
| SIGTERM 정상 종료 | PASS | `docker compose stop fms` 0.353초, `ExitCode=143`, `OOMKilled=false`, 로그 `FMS stopped (ticks=1788, tickFailures=0)` |
| `tickFailures` | PASS | 종료 로그 `tickFailures=0`(실행 중 tick 예외 0) |
| 재시작(`start`) | PASS | `fms-fms-1`·`fms-mqtt-1` 모두 `Up`, `FMS started: broker=tcp://mqtt:1883 … agvs=[…]`, 기동 1.104초 |
| FMS 재시작 후 E2E | PASS | 위 재시작 직후 `MosquittoE2ETest` 다시 실행: 계획 수신→자동 배차(`AGV-B01`)→order→상태 전이→완료(2구간) 통과 |
| E2E 후 브로커에 남는 세션 | PASS | `MosquittoE2ETest` 의 시험 클라이언트는 `cleanSession=true`(`PahoMessageBus.Config.withCleanSession`). 실행 전후 `$SYS` 클라이언트 3·구독 12 로 늘지 않음. 운영 FMS 는 기본 `cleanSession=false` 그대로 |


## AI 사용 (AGENTS.md §12)
- [x] AI 사용
AI가 만든 부분: `fms/` 전체(코드·테스트·Docker 파일·문서)
내가 확인한 방법(테스트 / 실행 / 직접 읽음): (사람이 채운다)
