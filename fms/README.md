# FMS — AGV 배차 서버 (T3-10)

> 팀원용 요약입니다. MQTT 메시지 형식과 연동 방법은 [`docs/INTEGRATION_GUIDE.md`](docs/INTEGRATION_GUIDE.md), 시뮬레이터 담당자에게 확인할 질문은 [`docs/AGV_INTEGRATION.md`](docs/AGV_INTEGRATION.md), 가정과 남은 일은 [`docs/ASSUMPTIONS.md`](docs/ASSUMPTIONS.md).

## 1. 시스템 역할

투입 계획을 받아 **차체 운반 task**를 만들고, **가장 가까운 쉬는 AGV**에 **VDA 5050 order**(지나갈 노드·간선)를 보냅니다. 진행 상황은 `fms/task`·`fms/assignment`로 OnTrack에 알립니다.

- 설비에는 직접 붙지 않고 **MQTT만** 봅니다. OnTrack과 별개의 Spring Boot 앱입니다(ADR-0006).
- 차 1대당 task: 셀이 있는 사양(CARGO·PASSENGER·WAV)은 **2건**(BF→셀, 셀→검사 Q1), 셀이 없는 사양(CHASSIS)은 **1건**(BF→Q1).
- 기준정보는 `docs/design/master-data/`(노드·간선·스테이션·AGV·사양·운영 기준)를 시작할 때 읽습니다. 없거나 틀리면 시작하지 않습니다.

```
OnTrack ─plan/released─▶ ┐
설비 DAS ─vehicle/event, equip/status, line/BF/status─▶ ├─▶ FMS ─order─▶ AGV(시뮬레이터)
AGV ─state, connection─▶ ┘            └─fms/task, fms/assignment─▶ OnTrack
```

## 2. 실행 방법

### 테스트 (Docker 불필요)
```
cd fms
./gradlew test                    # JDK 21 (Windows: .\gradlew.bat test)
./gradlew test -PjavaRelease=17   # JDK 17 만 있을 때
```
테스트는 팀 저장소의 `docs/design/master-data/`, `docs/design/fixtures/`를 직접 읽습니다(`fms/`의 상위 폴더 기준).

### 서비스로 실행 (Docker, 브로커 포함)
```
cd fms
docker compose -f compose.fms.yml up -d --build      # mosquitto(호스트 1884) + fms
docker compose -f compose.fms.yml logs -f fms        # "FMS started: broker=… agvs=[…]" 가 보이면 연결됨
docker compose -f compose.fms.yml down
```
- 이 파일은 프로젝트 이름이 `fms`입니다. **이미 같은 이름의 컨테이너가 떠 있으면 다시 만들어지므로**, 겹치지 않게 하려면 `docker compose -p 다른이름 -f compose.fms.yml …`로 실행하고 `FMS_BROKER_PORT`도 바꿉니다.
- 루트 `compose.yml`(DB + 브로커, 호스트 1883)은 건드리지 않습니다. 이 파일의 브로커는 호스트 `1884`(변수 `FMS_BROKER_PORT`)입니다.
- 이미 떠 있는 팀 브로커를 쓰려면 FMS만 실행하고 `FMS_MQTT_URL`을 그 브로커로 지정합니다.
- 종료(SIGTERM)하면 tick을 멈추고 MQTT를 정상 종료합니다. 브로커가 안 떠 있으면 재시도 후 실패하고, compose는 `restart: on-failure`입니다.

### 환경변수
| 변수 | 기본값 | 설명 |
|---|---|---|
| `FMS_MQTT_URL` | `tcp://localhost:1883` | 브로커 주소. compose에서는 컨테이너 안 주소 `tcp://mqtt:1883`으로 고정 |
| `FMS_MQTT_CLIENT_ID` | `fms-1` | MQTT client_id(`프로그램-번호` 형식). **FMS는 한 개만** 띄웁니다 |
| `FMS_TRAFFIC_ENABLED` | `true` | 교차로 점유(T3-42). 단방향 순환로 지도 전제. 옛 지도면 `false` (T3-115) |
| `FMS_JOURNAL_ENABLED` | `true` | 배차 기록 Redis 보관(T3-73). Redis가 없어도 FMS는 돈다(경고만) (T3-115) |
| `FMS_PRESTAGE_ENABLED` | `true` | 2구간 선행 대기(T3-111) (T3-115) |
| `FMS_MASTER_DATA_DIR` | `master-data` | 기준정보 JSON 폴더(컨테이너: `/app/master-data`로 마운트) |
| `FMS_TICK_MS` | `1000` | 통신 끊김 점검·배차 주기(ms) |
| `FMS_MQTT_CONNECT_ATTEMPTS` | `30` | 브로커 연결 재시도 횟수(1초 간격) |
| `FMS_BROKER_PORT` | `1884` | (compose 전용) 브로커의 호스트 포트 |
| `MASTER_DATA_DIR` | `../docs/design/master-data-loop` | (compose 전용, T3-115) 마운트할 기준정보 위치 |
| `FMS_E2E_MQTT_URL` | (없음) | (테스트 전용) 이미 떠 있는 FMS를 대상으로 `MosquittoE2ETest`를 실행할 브로커 |

## 3. 구현 범위

| 구분 | 상태 | 비고 |
|---|---|---|
| 계획 수신·task 생성, 같은 계획 재수신(덮어쓰기) | ✅ 구현·테스트 | 같은 `plan_id`는 차량 연결 전 unit만 변경 |
| 자동 배차(가장 가까운 쉬는 차체 AGV) | ✅ 구현·테스트 | 거리 = AGV 현재 노드→출발지 최단 길이, 동률은 AGV ID 순 |
| 경로 계산(Dijkstra, 같은 통로망) | ✅ 구현·테스트 | `route_matrix.json` 144쌍과 일치 |
| 셀 선택(기본 셀 → 점유·고장이면 S4) | ✅ 구현·테스트 | **배정 시점**의 설비 상태만 반영 |
| CHASSIS(셀 없음): BF→Q1 1건 | ✅ 구현·테스트 | |
| order 발행, AGV state로 task 상태 전이·완료 | ◑ 구현·테스트(가짜 AGV) | 위치·주행 여부로 **추정**(실제 AGV 미검증) |
| `fms/task`(`eta_s`·스테이션 ID), `fms/assignment` | ◑ 구현 | `eta_s`는 배정 시 1회 계산, 갱신 없음 |
| 중복 이벤트 제거(`msg_id`) | ◑ 구현 | AGV state는 `headerId`로 중복 제거 안 함 |
| AGV 통신 끊김(5초)·복구 | ◑ 구현 | 끊기면 task `BLOCKED`, 복구 시 재개. **재배정·타임아웃 없음** |
| 한 task의 오류가 다른 task 배차를 막지 않음 | ✅ 구현·테스트 | 사유(`INTERNAL_ERROR`)는 외부에 발행하지 않음 |
| 교차로 점유·대기(S05) | ❌ **미구현** | 두 AGV가 같은 교차로로 동시에 갈 수 있음 |
| 재배정(S06: AGV 끊김·수동·이동 중 셀 고장) | ❌ **미구현** | `REASSIGN_AGV_LOST`, `MANUAL` 발행 경로 없음 |
| 키트 공급(S07), 부품 AGV | ❌ **미구현** | 차체 AGV만 배정 |
| 충전 관리(S08), 배터리 반영 | ❌ **미구현** | 배터리는 읽기만 하고 배정에 쓰지 않음 |
| AGV 대수 비교(S12), 시간 배속(S16) | ❌ **미구현** | |
| `instantActions`(정지·재개·취소) 발행 | ❌ **미구현** | |

## 4. 테스트 현황

| 항목 | 결과 |
|---|---|
| 단위·계약·조립 테스트 (JDK 21.0.13, 11/16, `--no-daemon --max-workers=1`) | **PASS** — 128개 중 통과 126, 실패 0, 건너뜀 2(`FMS_E2E_MQTT_URL` 없을 때의 `MosquittoE2ETest` 2개). 브로커는 임베디드 Moquette(Mosquitto 아님). 사용자 경로에 한글이 있는 Windows 에서는 ASCII 경로(`subst`)에서 실행해야 한다 |
| 단위·계약·조립 테스트 (JDK 17, `-PjavaRelease=17`, 이전 실행) | PASS — 127개 중 건너뜀 2, 실패 0 |
| 실제 Mosquitto 2.0.22 + 컨테이너 FMS, 단일 시나리오 E2E | **PASS** (CHASSIS 수정 **이전** 이미지로 실행) |
| 브로커 재시작 후 재연결, SIGTERM 종료(`ExitCode=143`, `tickFailures=0`) | **PASS** (같은 이미지) |
| 최신 코드(`8ff8426`)로 다시 빌드한 컨테이너 + Mosquitto 2.0.22, `MosquittoE2ETest` 2개(CARGO 2구간, CHASSIS·CARGO 혼합) | **PASS** — 11/16, `docker compose -f compose.fms.yml up -d --build` 후 `FMS_E2E_MQTT_URL=tcp://localhost:1884`, JDK 21, 2개 중 실패 0·건너뜀 0. AGV·설비 DAS·OnTrack은 가짜 |
| CHASSIS·CARGO 혼합 시나리오(같은 JVM) | 임베디드 브로커 + 실제 `FmsRuntime`으로 **PASS** |
| Docker 컨테이너 개별 task 예외 주입 | **NOT_TESTED** (주입 방법이 없음. 단위 테스트가 검증) |
| `compose.fms.yml` 실행 | **PASS** (위 11/16 실행. 빌드·기동 성공, `FMS started` 로그 확인) |
| **실제 AGV 시뮬레이터 연동** | **NOT_TESTED** |
| CI | 이 PR은 `.github/`를 바꾸지 않아 **CI가 `fms`를 실행하지 않음** → **NOT_TESTED** |

## 5. 코드 구조

| 패키지 | 하는 일 | 대표 클래스 |
|---|---|---|
| `masterdata` | 기준정보 모델·JSON 로더 | `MasterDataLoader` |
| `route` | 같은 통로망 최단 경로 | `RouteFinder` |
| `cell` | 사양 → 목적 셀 | `CellSelector` |
| `task` | 계획→task, 차량 연결, 출발 조건, 상태 전이 | `TaskBoard` |
| `fleet` | AGV 위치·쉬는지·통신 상태(`Clock` 주입) | `FleetRegistry` |
| `dispatch` | 준비된 task → 가장 가까운 쉬는 AGV | `Dispatcher` |
| `mqtt` | 구독 → 도메인 → 발행, VDA 변환, 실행 조립 | `FmsMqttHandler`, `adapter/FmsRuntime` |

순수 Java 패키지는 Spring·MQTT 클라이언트를 import하지 않습니다(`ArchitectureTest`가 검사).

## 6. 먼저 알아둘 것

- **이벤트 형식**: 설비 DAS·시뮬레이터는 `interface.md` §3.5 형식(`event_type`, `step_id`, `phase`, 등록 이벤트에 `plan_id`·`plan_seq`)으로 보내야 합니다. Confluence 「작업지시서」 v3와 다릅니다. 자세한 비교는 `docs/INTEGRATION_GUIDE.md` §6.
- AGV는 **픽업 노드에서 정지**해야 하고, 완료 시 **남은 노드·간선을 비우고 `orderId`를 유지**해야 합니다(`docs/INTEGRATION_GUIDE.md` §5).
- `edgeId`는 기준정보에 ID 열이 없어 `"{from}->{to}"`로 만듭니다.
