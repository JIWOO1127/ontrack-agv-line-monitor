# FMS 가정과 막힌 것 (T3-10 구현 기준)

근거(11/16 갱신): `docs/plan/T3-10.md`, `docs/design/interface.md`, 기능 명세서 v2(Confluence), `docs/design/master-data/*.json`. AGENTS.md §3~5·9~13 과 CI 도 읽었다. 테스트는 팀 저장소의 `docs/design/master-data/`·`fixtures/` 를 직접 읽는다(복사본 없음).
아래 ID 는 코드 주석(`A-…`)과 같다. 확인 결과가 오면 이 표를 갱신하고 코드의 해당 주석을 지운다.

## 1. 가정 (코드에 반영됨, 확인 필요)
| ID | 가정 | 위치 | 틀렸을 때 |
|---|---|---|---|
| A-ID | task_id 형식 `{planId}-{seq}-{unit}-L{leg}` (orderId 로 그대로 쓰임) | `Task.idOf` | 형식만 교체 |
| A-LAYER | 기능 패키지 안 계층 폴더는 순수 코드 `domain`, 외부 연동 `adapter`(AGENTS.md §5 의 `controller·service·repository·domain·dto` 중 HTTP·DB 가 없는 FMS 에 맞춘 변형) | 패키지 구조 | 폴더 이동 |
| A-BUILD | Gradle Groovy DSL, Spring Boot 4.1.2(Jackson 3), Java 21 기본(`-PjavaRelease=17` 로 낮춤) | `build.gradle` | 팀 규약에 맞춤 |
| A-CHASSIS | 셀 단계가 없는 사양(기준정보 `default_cell`="없음", CHASSIS)은 차 1대당 **task 1건**(BF → 검사 Q1). `fms/task` 는 `from_station=ST-BF-OUT`, `to_station=ST-Q1-IN`. **제한**: 차량이 붙기 전 계획 덮어쓰기로 사양이 셀 있음↔없음으로 바뀌면 task 개수가 달라지므로 그 변경은 무시한다. 근거: 작업지시서(Confluence)의 "CHASSIS 8번 단계 없음(BF → Q1)", `interface.md` §3.5 | `TaskBoard.applyPlan`(`hasCellStage`), `FmsRuntime` | 두 구간으로 나누는 것으로 바뀌면 `hasCellStage` 판정만 교체 |
| A-ISOLATE | 배차 라운드에서 task 하나를 처리하다 `RuntimeException` 이 나면 그 task 만 `INTERNAL_ERROR` 로 대기시키고 나머지는 계속 배정한다. 이 사유는 아직 외부에 발행하지 않는다(`Round.waiting` 미사용) | `Dispatcher.dispatch` | 사유를 `fms/task` 로 내보내는 것은 별도 작업 |
| A-OVERWRITE | 같은 plan_id: 오래된 version 무시, 내용 같으면 무시, 다르면 덮어쓰기. 덮어쓰기는 **차가 연결·출발하지 않은 unit** 만 바꾸고 사라진 unit 은 취소, 연결된 unit 은 유지 | `TaskBoard.applyPlan` | 규칙 교체 |
| A-ORDER | 배차 대기열 순서: priority 내림차순 → planned_start 오름차순(없으면 뒤) → plan·seq·unit·leg | `TaskBoard.readyTasks` | 규칙 교체 |
| A-CELL | 설비 상태를 받기 전까지 모든 셀은 정상·비어 있음. 셀 후보는 default → overflow 둘뿐. 이미 다른 task 가 목적지로 잡았거나 차가 있는 셀은 "찬" 것으로 본다 | `Dispatcher`, `TaskBoard.reservedCells` | 상태 입력 연결 시 교체 |
| A-DISPATCH | 가까움 = AGV 현재 노드(lastNodeId)→출발지 노드 최단 길이(그 AGV 통로망 안). 동률은 AGV ID 사전순. 경로가 없는 AGV 는 건너뛰고 다른 후보를 본다 | `Dispatcher` | 거리표(`route_matrix`)로 교체 가능 |
| A-PRG | 진행 판단: order 수락(ASSIGNED→TO_PICKUP), 출발지 노드 정지(LOADING), 주행 시작(TO_DROPOFF), 도착지 노드 정지(UNLOADING), order 의 남은 노드·간선·액션 없음(COMPLETED). 보고 한 번에 한 단계 | `TaskBoard.onAgvProgress` | 적재/하역 액션 상태를 알면 교체 |
| A-COMM | 통신 끊김: 마지막 state 후 **5초 초과**(정확히 5초는 정상) 또는 connection 이 OFFLINE/CONNECTIONBROKEN. state 를 못 받은 AGV 는 NEVER_SEEN(후보 아님). 기준값은 `settings` 로 와야 하나 기본 5초 | `FleetRegistry`, `MasterData.Settings` | 값만 교체 |
| A-BLOCK | AGV 끊김 → 그 AGV 의 진행 중 task 는 BLOCKED(원래 단계 보존), 복구되면 재개. 재배정(S06)은 11/17~19 범위라 하지 않음 | `FmsMqttHandler.tick` | S06 구현 시 교체 |
| A-RESTART | FMS 재시작 시 진행 중 task 는 유실된다(작업 보드가 메모리에만 있음). **시연 중 FMS 재시작 금지.** 계획이 retained 로 발행돼 있으면 재구독 때 task 가 다시 만들어질 수 있으나(미검증), AGV 의 진행 중 order 와는 이어지지 않는다 | `TaskBoard`(메모리) | 저장소(DB·Redis) 도입 시 교체 |
| A-JOURNAL | `fms/task`·`fms/assignment`를 보낼 때 Redis Stream `fms:journal`에 먼저 남기고(T3-73, 기본 꺼짐 `fms.journal.enabled=false`), OnTrack의 `ontrack/v1/ontrack/resync-request`(since)에 그 뒤 기록을 원래 토픽 그대로 다시 보낸다. 보관 24시간, 1분마다 지난 것을 지운다. Redis가 없거나 끊기면 1초 안에 실패하고 발행은 계속한다. Stream ID는 Redis 시계라 FMS와 Redis가 같은 PC에서 돈다고 가정한다(since는 저장한 ts로 거른다) | `journal/adapter/JournalingMessageBus`, `ResyncResponder`, `RedisStreamJournal` | interface.md §3.11(제안)로 교체 |
| A-VDA | VDA 5050 **표준 필드명**으로 state/connection 을 읽고 order 를 만든다. version `"2.1.0"`(`VdaOrderBuilder`), manufacturer `"ontrack"`, serialNumber=AGV ID, edgeId `"{from}->{to}"`, **actions 는 비어 있음**(적재/하역 액션 미정) | `VdaParser`, `VdaOrderBuilder` | interface.md 로 교체 |
| A-MSG | `fms/task`·`fms/assignment` 는 계약 §3.7·3.8 필드를 담는다. `eta_s` 는 배정 시 계산한 뒤 AGV 가 노드를 지날 때 다시 계산(상태가 같아도 5초 이상 달라지면 revision 을 올려 다시 발행, PLANNED 는 null, 완료 시 0), `prev_agv_id` 는 재배정 미구현이라 항상 null. QoS1, retain 없음 | `FmsMessages` | interface.md §3.6~3.9 로 교체 |
| A-PARK | 대기 자리 복귀(T3-92, 운영 기준 `대기 자리 복귀`=켜짐일 때만, 기본 꺼짐): 통신 정상·오류 없음·멈춤, task·충전·재배정 정리·즉시 명령 없음, 집이 아님이 `대기 자리 복귀 대기 시간`(없으면 10초) 동안 이어지면 자기 home_station 노드로 `PARK-` order 하나. fms/task 없음  점유(#139)를 켜면 이 order 도 점유 허가를 받고, 길을 막는 AGV 치우기(`evictIdleBlockers`)와 같은 `parkOrders`·`sendParkOrder`를 써서 한 AGV 에 PARK order 는 하나 | `ParkPolicy`, `FmsMqttHandler.issueParkOrders` | 조건·시간 교체 |
| A-PARK-PREEMPT | 쉬는 AGV 가 없어 기다리는 task 가 있을 때만 같은 종류의 복귀 중 AGV 를 cancelOrder 로 멈춰 쓴다. 쉬는 AGV 가 있으면 그 AGV 가 배정된다(복귀 중 AGV 가 더 가까워도). 복귀 order 가 열린 AGV 는 배차에서 뺀다(출발 전 task order 를 보내면 "진행 중 다른 주문"으로 거절되므로) | `FmsMqttHandler.preemptParking`, `parkOrderOpen` | 가까운 쪽을 고르게 바꿈 |
| A-PARK-CHARGE | 복귀 중 배터리가 기준 아래로 떨어져도 복귀를 끊지 않는다. 집에 도착하면 충전 관리가 바로 충전 order 를 낸다 | 충전 관리(`ChargeManager.decide` 는 멈춘 AGV 만) | 복귀 취소 후 충전 |

## 2. 남은 일
| 막힌 것 | 필요한 입력 | 영향 |
|---|---|---|
| (해결) 기준정보 JSON 로더, 단계 1 완료 기준 | `MasterDataLoader` + `RouteMatrixTest`: 144쌍의 node_path·length_m 일치 | 없음 |
| (해결) vehicle/event·equip/status·line/BF/status 구독 | 구현·테스트 완료. 셀 상태는 설비 ID 앞 구역(`S2-EQ1`→`S2`)으로 묶음: 하나라도 FAULT 면 고장, 차 번호 있는 설비가 있으면 사용 중 | 구역 규칙이 equipment.json 의 zone_id 와 다르면 교체 |
| `instantActions`(`stopPause`·`startPause`·`cancelOrder`) | interface.md §4 | 정지 권고 연동은 이번 범위 밖 |
| (해결) 재연결·SIGTERM·`tickFailures`·FMS 재시작 후 E2E | 원본 `compose.yml`(Mosquitto 2.0.22)에서 확인: 재연결 PASS, SIGTERM 0.353초·`ExitCode=143`, `tickFailures=0`(`ticks=1788`), 재시작 후 E2E PASS | 결과 표는 `docs/PR_STEP0.md` |
| (해결) E2E 시험 클라이언트가 브로커에 오프라인 세션을 남김 | `PahoMessageBus.Config.cleanSession`(기본 false, 운영 FMS 불변)을 추가하고 `MosquittoE2ETest` 시험 클라이언트만 `true`. `PahoSessionTest` 3개로 확인(영속 세션은 오프라인 메시지 수신, 1회용 세션은 흔적 없음) | 옵션을 쓰지 않은 예전 E2E 실행이 남긴 세션은 브로커를 다시 시작해야 사라짐 |
| Java 21 로 실행한 테스트, `compose.fms.yml` 실행 | (작성 당시 기록) 이 PC 는 JDK 17 만 있고 팀 저장소의 `compose.fms.yml` 로 `up` 한 적 없음 | **이후 11/16 검증으로 해소.** `compose.fms.yml` 은 11/16 최신 코드(`8ff8426`)로 빌드·기동해 `MosquittoE2ETest` 2개 PASS(`FMS_E2E_MQTT_URL=tcp://localhost:1884`). Java 21(Temurin 21.0.13)은 11/16 `./gradlew cleanTest test` 로 128개 중 126 통과·0 실패·2 건너뜀(`MosquittoE2ETest`, `FMS_E2E_MQTT_URL` 없음) 확인. Windows 사용자 경로에 한글이 있으면 Gradle 테스트 워커가 클래스를 못 찾으므로 ASCII 경로(`subst`)에서 실행했다. 원본 `compose.yml`(같은 내용, 포트 변수만 다름)은 실행 확인 |
| 실제 Mosquitto(Docker) 대상 검증 | (작성 당시 기록) 이 PC 에 Docker 가 없어 실행하지 못함 | **이후 11/16 검증으로 해소.** 조립 테스트는 임베디드 Moquette 로 통과하고, `compose.fms.yml` 로 띄운 Mosquitto 2.0.22 에서는 `MosquittoE2ETest` 로 확인했다(최신 코드 `8ff8426`). 두 환경의 결과를 섞어 쓰지 않는다 |
| 실제 AGV 시뮬레이터·설비 DAS·OnTrack 연동 | 각 프로그램 | 가짜 발행으로만 검증 |

## 3. 이번에 제거한 것(이전 구현에서)
`ProductionLink`(인계·취소·terminal 통지), `RetryPolicy`/재전송, 자체 `OrderCommand`·게이트웨이 mock, `demands[]` 입력, DB write-behind(JDBC/Flyway/Testcontainers), Python 참조 구현·fixture — **삭제하지 않고** `../_archive/ontrack-v0/` 로 옮겼다. 필요하면 거기서 되살린다.
