# T3-ZZZ FMS 2구간 선행 대기 계획

- 상태: 코드·테스트 작성 완료, **테스트 실행 전**(11/22). 계획 OK 받음(결정 1·2·3 그대로, 4·5는 아래 "11/22 변경"). PR이 머지되면 이 파일은 지운다(AGENTS.md §13).
- 브랜치: `feat/T3-ZZZ-fms-prestage` (워크트리 `C:\study\wt-fms-prestage`, 기준 `origin/main` 4a44cff). 이슈 번호가 정해지면 바꾼다.
- 제약: 같은 PC에서 부하 테스트 측정 중. **gradle(빌드·테스트)과 docker는 사용자가 "측정 끝"이라고 할 때까지 돌리지 않는다.** push·PR은 사용자가 말할 때만. main 병합은 발표(11/24) 뒤.
- 바꾸지 않는 것: 기준정보(시트, `docs/design/master-data*`), 계약(`interface.md`), §10 파일(build.gradle, compose, AGENTS.md 등).

## 1. 목표와 근거

셀 작업이 끝나기 직전에, 쉬는 차체 AGV를 그 셀 도킹으로 미리 보낸다. 2구간(셀→Q1) 픽업 대기를 줄인다.

근거(리허설 run2 전체, 측정값. 사용자가 준 숫자):
- 정지 7번 모두 주원인이 B(배차·셀 예약).
- 셀 유휴 4,838초 = 2구간 AGV 기다림 2,159초(45%) + 다음 차 기다림 2,679초.
- NO_CELL 시간 중 43%는 셀이 작업 중인 때.

이 작업은 "2구간 AGV 기다림" 몫을 줄인다. 셀 예약은 leg 2 AGV가 차를 싣고 떠날 때 풀린다. 그래서 2구간 픽업이 빨라지면 다음 leg 1의 NO_CELL도 짧아진다(가정, 재리허설로 확인).

## 2. 지금 동작 (코드로 확인함)

| 항목 | 지금 동작 | 위치 |
| --- | --- | --- |
| task 생성 | 차 1대당 leg 1(BF→셀)·leg 2(셀→Q1)를 PLANNED로 만든다 | `TaskBoard.applyPlan` |
| leg 2 ready | 셀 단계 `END` + `result=OK`이고, step_id가 leg 1 목적지 셀과 같을 때 | `TaskBoard.java:346-353` |
| 셀 START | 쓰지 않는다. `onStep`은 BF ARRIVE와 셀 END만 본다 | `TaskBoard.java:336-355` |
| 셀 예약 | leg 1이 AGV를 잡은 동안 + leg 1 완료 뒤 leg 2가 TO_DROPOFF 전까지 예약. 예약된 셀로는 leg 1을 주지 않는다(NO_CELL) | `TaskBoard.reservedCells` 165-186, `Dispatcher.java:125-133` |
| 배차 | ready task마다 쉬는 차체 AGV 중 출발지까지 최단 거리. 동률이면 AGV ID 순 | `Dispatcher.java:147-176` |
| 배차 제외 | 충전 대상 + PARK order가 열린 AGV | `FmsRuntime.java:127-129` |
| PARK order | orderId `PARK-{agv}-{ms}-{seq}`. 보낼 때 `parkOrders`에 넣고, 도착(그 order + 남은 경로 없음 + 정지) 또는 거절이면 지운다 | `FmsMqttHandler.java:1132-1143, 1196-1220` |
| 대기 자리 복귀 | 일 없는 AGV가 10초 이어지면 home으로 PARK order. 운영 기준 `대기 자리 복귀=켜짐`일 때만 | `FmsMqttHandler.issueParkOrders` 1175-1193 |
| 복귀 중 AGV 끊기 | 쉬는 AGV가 없어 기다리는 task(NO_IDLE_AGV)가 있으면 열린 PARK order에 cancelOrder. **`park`(복귀)가 켜져 있을 때만 동작** | `preemptParking` 1227-1256 |
| OnTrack | orderId가 `PARK-`로 **시작하면** 복귀 중 AGV로 센다(BF ETA 후보) | `backend/.../AgvPositionEtaSource.java:36, 135` |
| 쉬는 AGV | 통신 정상 + 오류 없음 + 정지 + 위치 앎 | `FleetRegistry.AgvSnapshot.idle` |
| 이동 시간 | 경로 길이 ÷ 무적재 속도(1.2 m/s). 교차로 저속·도킹 접근 속도는 넣지 않는다 | `RemainingTime` |
| 지도 | 셀 도킹 `D_S1~D_S4`는 `V_Sx`에서 갈라지는 3.8 m 곁가지(한 칸). 순환로 위가 아니다. 쉬는 차체 AGV 자리는 `D_WB~D_WB4`(BF 동쪽) | `docs/design/master-data-loop/edges.json, stations.json` |
| 셀 사이클 | `zones.json` cycle_sec: S1 240, S2 220, S3 600. S4는 문자열 "사양별 셀과 같음". FMS 로더는 아직 zones를 읽지 않는다 | `MasterDataLoader` |
| START 재전송 | 계약상 NG 뒤 재작업은 같은 공정에서 START→END를 다시 보낸다(ARRIVE 없음) | `interface.md §3.5` |

## 3. 바꿀 동작

### 3.1 흐름
1. 셀 START를 받으면 정책에 "셀, 차, 사양, 시작 시각"을 넣는다. 예상 끝 = 시작 + 사이클.
2. 판단할 때마다(`afterChange`), 작업 중인 셀 가운데 아래를 모두 만족하는 셀을 찾는다.
   - (a) 그 차의 leg 2가 아직 ready가 아니다
   - (b) 도킹이 비어 있다
   - (c) 그 셀로 가고 있거나 이미 가 있는 선행 대기 AGV가 없다
   - (d) 아직 제한 시간(예상 끝 + 60초)을 넘지 않았다
3. 그런 셀에 대해, 고를 수 있는 쉬는 차체 AGV 중 도킹에 가장 빨리 닿는 AGV를 고른다. `지금 ≥ 예상 끝 − 이동 시간 − 여유`이면 PARK order로 도킹 노드에 보낸다.
4. END+OK로 leg 2가 ready가 되면 기존 Dispatcher가 붙인다. 도킹에 있는 AGV는 거리 0이라 가장 가깝다. **배정 코드는 새로 만들지 않는다.** 다른 AGV가 붙으면 이유를 로그로 남긴다.
5. (11/22 변경) 선행 대기 AGV가 **아직 도킹으로 가는 중**에 END+OK가 오면, 그 셀의 leg 2를 그 AGV 몫으로 잡아 둔다(`Dispatcher.reservedFor`). 취소하지 않고 도착을 기다린다(순환로·교차로 위 정차를 만들지 않기 위해). 도착하면 PARK order가 닫혀 쉬는 AGV가 되고, 기존 Dispatcher가 바로 배정한다.
   - 잡아 둔 것을 푸는 때: 그 AGV가 후보에서 빠지는 상태(통신 끊김·충전·재배정 정리·격리), order 거절·도킹 밖에서 끝남, 시간 한도(보낸 시각 + 이동 시간 + 제한 시간 60초). 풀리면 기존 규칙대로 가장 가까운 다른 AGV.
   - Dispatcher 자체도 잡아 둔 AGV가 모르는 AGV·통신 비정상·격리이면 잡지 않은 것으로 본다.
   - 잡아 둔 AGV는 같은 라운드의 다른 task(BF leg 1 등)에 주지 않는다.
   - 대기 사유는 `RESERVED_AGV_NOT_READY`. `NO_IDLE_AGV`가 아니므로 복귀 중 끊기(`preemptParking`)를 부르지 않는다. 또 leg 2가 기다리는 선행 대기 AGV는 `preemptParking`이 멈추지 않는다.

### 3.2 새 클래스: `park/domain/PreStagePolicy` (순수 Java)
ParkPolicy처럼 시각을 인자로 받는다. 공유 상태는 `ConcurrentHashMap`(AGENTS §5).

```java
public final class PreStagePolicy {
    public record Settings(boolean enabled, Duration margin, Duration timeout) {
        public static Settings off();                    // 꺼짐, 10초, 60초
    }
    /** 고를 수 있는 AGV 하나와 그 셀 도킹까지 걸리는 시간 */
    public record Candidate(String agvId, Duration travel) {}
    /** 보낼 것: 이 AGV를 이 셀 도킹으로 */
    public record Send(String cellId, String agvId) {}

    PreStagePolicy(Settings s, Map<String, Duration> cycleOfCell, Map<String, String> defaultCellOfSpec);

    boolean onStart(String cell, String vehicleNo, String spec, Instant at); // 새 작업이면 true. END 없이 같은 차의 START가 또 오면 false(무시)
    Optional<String> onEnd(String cell, String vehicleNo);                  // 작업을 지우고, 선행 대기 AGV가 있었으면 돌려준다
    List<Send> decide(Instant now, Predicate<String> leg2ReadyOfVehicle,
                      Predicate<String> dockOccupied, Function<String, List<Candidate>> candidatesForCell);
    void sent(String cell, String agvId, String orderId);                   // 실제로 보냈을 때만 기록
    List<String> expire(Instant now);                                      // 제한 시간이 지난 선행 대기를 풀고 그 AGV 목록
    void release(String agvId);                                             // 핸들러가 "더는 선행 대기가 아님"을 알림
    boolean isStaged(String agvId);
    Optional<String> stagedOrderOf(String agvId);
    Optional<String> cellOf(String agvId);
}
```
- 사이클: 셀 사이클을 쓴다. 셀 사이클을 모르면(S4) 그 차 사양의 기본 셀(default_cell) 사이클을 쓴다. 둘 다 모르면 그 작업은 선행 대기를 하지 않는다.
- 한 라운드에서 한 AGV를 두 셀에 주지 않는다. 후보는 이동 시간 → AGV ID 순.
- 꺼짐이면 모든 메서드가 아무것도 하지 않는다(`onStart` false, `decide` 빈 목록).

### 3.3 핸들러(`FmsMqttHandler`) 연결만
- `enablePreStage(PreStagePolicy, PreStageRoutes)`: 기본은 null(꺼짐) → 기존 동작 그대로.
  - `PreStageRoutes`(park/domain 인터페이스): `Optional<Route> find(agvId, fromNode, toNode)`. 런타임이 RouteFinder로 만든다.
- `onStep`: 기존 `board.onStep` 다음에, phase가 START/END이고 step_id가 그 차의 leg 1 목적지 셀이면 정책에 알린다.
- `afterChange` 순서: 충전 → 배차 → (새) leg 2 배정 로그 → 점유 → 치우기 → 복귀 중 끊기 → **(새) 선행 대기 정리·보내기** → 대기 자리 복귀.
  - 선행 대기를 복귀보다 먼저 한다. 같은 순간에 고른 AGV가 home으로 가지 않게 한다.
- 고를 수 있는 AGV: 지금 `parkEligible`의 앞부분(쉬는 상태, task 없음, 충전 관련 없음, 재배정 정리 중 아님, 즉시 명령 대기 없음, PARK order 없음)을 `freeForIdleMove`로 뽑아 같이 쓴다. 여기에 차체 AGV + 이미 선행 대기 아님을 더한다. **`parkEligible` 결과는 바뀌지 않게 뽑기만 한다.**
- 도킹이 찼다 = 어떤 AGV의 lastNodeId가 그 도킹 노드 / 또는 AGV를 잡은 task의 출발지·도착지 노드가 그 도킹.
- `parkEligible`: 선행 대기 중인 AGV면 false(대기 자리 복귀를 하지 않음).
- `preemptParking`: 조건을 `park == null` → `park == null && preStage == null`로 넓힌다. AGV 종류는 두 정책 중 있는 쪽에서 읽는다. **둘 다 꺼짐이면 지금과 같다.**
- orderId: `PARK-STAGE-{cell}-{agv}-{ms}-{seq}`. 보내는 곳은 기존 `sendParkOrder` 하나(점유 허가 포함).

### 3.4 선행 대기를 푸는 때 (풀면 일반 쉬는 AGV → 대기 자리 복귀 규칙을 따른다)
| 때 | 로그 |
| --- | --- |
| END+OK (정상). leg 2가 그 AGV에 붙으면 끝 | 다른 AGV가 붙으면 `prestage: cell=S2 leg2 → AGV-B03 (staged AGV-B01: 아직 가는 중/다른 일/…)` |
| END+NG: 바로 푼다. 재작업 START가 오면 새 작업으로 다시 판단 | 푼 이유 |
| 제한 시간: 예상 끝 + 60초가 지나도 leg 2가 ready가 아님 | 푼 이유 |
| 그 AGV가 task를 받음(BF 등), 충전 대상이 됨, 통신 끊김, 격리·재배정 정리 | 푼 이유 |
| 그 AGV의 PARK-STAGE order가 취소(복귀 중 끊기)·거절되거나 도킹이 아닌 곳에서 끝남, 또는 다른 PARK order(치우기)가 나감 | 푼 이유 |

### 3.5 설정 (기준정보는 바꾸지 않음. 환경 변수로 켠다)
| 환경 변수 | 기본값 | 뜻 |
| --- | --- | --- |
| `FMS_PRESTAGE_ENABLED` | `false` | 켜기 |
| `FMS_PRESTAGE_MARGIN_SECONDS` | `20` | 여유: 예상 끝보다 이만큼 먼저 닿게 보낸다(11/22: 10 → 20, D4) |
| `FMS_PRESTAGE_TIMEOUT_SECONDS` | `60` | 제한 시간: 예상 끝 + 이 시간이 지나도 leg 2가 ready가 아니면 푼다 |

`FmsConfiguration`(@Value, relaxed binding) → `FmsRuntime.PreStageConfig` → 켜짐일 때만 `handler.enablePreStage(...)`. 꺼짐이면 아무것도 붙이지 않는다.

## 4. 결정 (D)

- **D1 켜는 곳 = 환경 변수.** 기준정보·계약을 이번에 바꾸지 않기 때문. 효과가 확인되면 운영 기준 시트로 옮기는 안을 §8에 남긴다.
- **D2 사이클 = zones.json `cycle_sec` 읽기.** 파일은 그대로 두고 `MasterDataLoader`에 읽는 메서드만 더한다(`cellCycles(dir)`). 숫자가 아닌 값("사양별 셀과 같음")은 "모름"으로 둔다. `MasterData` 레코드는 바꾸지 않는다(기존 생성자 호출이 많아서).
- **D3 시작 시각 = FMS가 START를 받은 시각.** 지금 파서는 `ts`를 읽지 않는다. 같은 PC·같은 브로커라 차이가 작다(가정). 파서 변경을 줄인다.
- **D4 이동 시간 = 경로 길이 ÷ 무적재 속도.** 기존 ETA와 같은 계산이다. 교차로 저속(0.5 m/s)·도킹 접근(0.2 m/s, 곁가지 3.8 m면 약 19초)은 넣지 않아 실제보다 짧게 나온다. **(11/22) 기존 ETA 코드(`RemainingTime`)에 도킹 접근·교차로 저속 계산이 없음을 확인했다. 그래서 여유 기본값을 20초로 올린다.** 도킹 곁가지 대기는 순환로를 막지 않으므로 일찍 닿는 쪽이 낫다(사용자 결정). 재리허설에서 "도착 시각 − END 시각"을 재서 다시 정한다.
- **D5 같은 START 두 번:** msg_id가 같으면 기존 중복 제거가 버린다. msg_id가 달라도 END 없이 같은 차·같은 셀의 START가 또 오면 무시한다. END 뒤의 START는 재작업(새 작업)으로 본다.
- **D6 orderId에 `PARK-` 접두어 유지.** OnTrack이 `startsWith("PARK-")`만 보므로 선행 대기 AGV도 "복귀 중(취소해서 바로 쓸 수 있는) AGV"로 센다. FMS가 실제로 끊어 쓸 수 있으니 의미가 맞다. FMS 안에서도 접두어로 판단하는 코드는 없다(`parkOrders` 맵으로 판단).
- ~~D7 "다른 AGV가 붙음"은 로그만.~~ **(11/22 사용자 결정으로 바뀜)** 가는 중인 선행 대기 AGV는 그 셀의 leg 2에 한해 후보로 잡아 둔다(§3.1-5).
  - 방식: 취소하지 않고 도착을 기다린다(사용자 선택 1번). 잡아 두는 장치는 `Dispatcher.reservedFor(task → AGV)` 훅이다(사용자 선택 1번). 가장 가까운 AGV·동률 규칙은 그대로이고, 후보만 줄인다.
  - 그래도 다른 AGV가 붙으면(잡아 둔 것이 풀린 경우) 푼 이유와 함께 로그로 남긴다: `prestage leg2 task=… -> agv=… (staged released earlier: AGV-B01 LINK_LOST)`.

### 11/22 구현 중 정한 것 (사용자 지시: 묻지 말고 추천안으로 정하고 이유를 남김)

- **D8 점유가 켜져 있으면 PARK-STAGE도 기존 `sendParkOrder`로 점유 허가를 받는다.** 2노드 이상 허가가 없으면 보내지 않는다. 정책에도 기억시키지 않고(`sent`를 부르지 않음) 다음 판단에서 다시 본다.
  - 이유: 교차로 정차 금지·고리조건(T3-109)은 점유 관리자가 지킨다. PARK order와 같은 길로 보내야 새 예외가 생기지 않는다.
- **D9 leg 2가 기다리는 선행 대기 AGV는 `preemptParking`이 멈추지 않는다.**
  - 이유: 이미 준비된 task 몫인 AGV다. 멈추면 순환로 위에 서고, 잡아 둔 것이 풀려 leg 2가 먼 AGV를 기다린다. BF task는 다른 PARK AGV를 멈추거나 쉬는 AGV를 기다린다.
- **D10 잡아 둔 AGV는 같은 배차 라운드의 다른 task(앞선 BF leg 1 등)에 주지 않는다.**
  - 이유: 도착한 순간 대기열 앞의 다른 task가 그 AGV를 가져가면 "도착 즉시 leg 2"가 깨진다.
- **D11 zones.json이 없거나 읽을 수 없으면 사이클을 모르는 것으로 둔다(빈 맵).** FMS 시작은 막지 않는다.
  - 이유: 선행 대기는 선택 기능이다. 기존 필수 시트(nodes 등)는 지금처럼 없으면 시작하지 않는다.
- **D12 `Task`·`TaskBoard`는 바꾸지 않는다.** `Task.holdsAgv()`가 패키지 전용이라, 도킹 점유는 `board.busyAgvs()` + `activeTaskOf()`로 판단한다.
  - 이유: 범위를 작게 유지한다(AGENTS §13-5).
- **D13 도킹 노드를 모르면 "찼다"로 본다(보내지 않음).** 길이 없으면 그 AGV는 후보에서 뺀다.
  - 이유: 모르는 곳으로 보내지 않는 안전 쪽.
- **D14 정책이 꺼짐(`enabled=false`)이면 `enablePreStage`가 아무것도 붙이지 않는다.** `Dispatcher.reservedFor`도 기본값(아무것도 잡지 않음) 그대로다.
  - 이유: "꺼짐이면 지금과 완전히 같다"를 코드 경로로 보장한다.
- **D15 로그는 `prestage ` 로 시작하는 한 줄(INFO).** 종류: `start`, `send`, `arrived`, `release`(이유 포함), `leg2`(받은 AGV, 선행 대기 AGV, 픽업 거리).
  - 이유: 재리허설에서 로그만 grep해 "보낸 수 / leg 2를 그 AGV가 받은 수 / 다른 AGV가 받은 수와 이유 / 제한 시간으로 푼 수"를 셀 수 있게.
- **D16 푼 이유 코드:** `END_NG`, `WORK_TIMEOUT`, `ARRIVAL_TIMEOUT`, `LINK_LOST`, `TASK_ASSIGNED`, `CHARGE`, `REASSIGN`, `OTHER_PARK_ORDER`, `ORDER_ENDED_OFF_DOCK`, `OTHER_TASK`, `LEG2_TO_OTHER`.
- **D18 감시는 셸 루프가 아니라 계속 떠 있는 Python 프로세스 하나(`watch3.py`)로 한다.**
  - 이유: 30초마다 분석 프로세스를 새로 띄우면 상태를 매번 처음부터 만들어야 한다. 메모리에 두면 새 줄만 넣으면 된다. 재시작에 대비해 체크포인트를 남긴다.
- **D19 집계 코드는 새로 쓰지 않고 `analyze.py`를 클래스로 옮긴다.** 원본은 `analyze_orig.py`로 두고, 같은 결과인지 시험으로 확인한다.
  - 이유: run2와 같은 방법으로 비교해야 한다(사용자 요구).
- **D20 한 주기에 최대 8 MB만 읽는다(처음 64 MB → 11/22 실측 뒤 8 MB).** 밀린 양이 많으면 다음 주기로 넘긴다.
  - 이유: 감시가 한 번에 CPU·디스크·메모리를 오래 잡지 않게(run2 녹화 공백 재발 방지). run2 전체 녹화 실측에서 64 MB씩이면 최대 메모리가 420 MB, 8 MB씩이면 70 MB였고 시간은 2.0 s → 2.2 s로 거의 같았다. 리허설 중 30초에 붙는 양은 약 0.6 MB(155 MB ÷ 127분 ÷ 2)라 평소에는 한 번에 다 읽는다.
- **D21 사후 분석의 AGV 상태에 "도킹으로 선행 대기 이동"을 따로 둔다.** 쉬는 AGV 계산에서는 복귀 중처럼 "취소해서 쓸 수 있음"으로 본다.
  - 이유: 복귀 중 시간과 섞이면 run2와 비교가 흐려진다. 반대로 바쁜 AGV로 세면 "쉬는 AGV 0대" 시간이 부풀려진다.
- **D17 문서 변경안(§8)은 이번에도 반영하지 않는다.** fms README 환경변수 표도 §8에 안으로만 둔다.
  - 이유: 사용자 지시("새 설정은 문서 변경안으로만").

## 5. 바꿀 파일

| 파일 | 변경 |
| --- | --- |
| `fms/.../park/domain/PreStagePolicy.java` | 새 파일. 판단 전부 |
| `fms/.../park/domain/PreStageRoutes.java` | 새 파일. 경로 찾기 인터페이스(테스트에서 가짜로 바꿀 수 있게) |
| `fms/.../mqtt/FmsMqttHandler.java` | 연결만: `enablePreStage`, `onStep` 알림, `afterChange` 한 줄, `freeForIdleMove` 뽑기, `parkEligible`·`preemptParking` 조건, 로그 |
| `fms/.../masterdata/adapter/MasterDataLoader.java` | `cellCycles(dir)` 추가(zones.json 읽기만) |
| `fms/.../mqtt/adapter/FmsRuntime.java` | `PreStageConfig` + 새 전체 생성자(기존 생성자는 `off()`로 위임) |
| `fms/.../mqtt/adapter/FmsConfiguration.java` | 환경 변수 3개 |
| `fms/.../dispatch/domain/Dispatcher.java` | (11/22) `reservedFor` 훅 + 대기 사유 `RESERVED_AGV_NOT_READY`. 기본은 아무것도 잡지 않음 |
| 테스트(아래 §6) | 새 파일 5개 |

`TaskBoard`, `Task`, `ParkPolicy`는 바꾸지 않는다.

## 6. 테스트 (실패하는 테스트부터, 실행은 "측정 끝" 뒤)

### 6.1 `park/domain/PreStagePolicyTest` (단위)
1. 보내는 시점: 사이클 220초, 이동 30초, 여유 10초 → 179초에는 안 보내고 180초에 보낸다
2. 이동 시간이 다른 두 AGV 중 빨리 닿는 AGV를 고르고, 그 AGV의 이동 시간으로 시점을 정한다
3. 도킹이 차 있으면 보내지 않는다
4. 쉬는 AGV가 없으면 보내지 않는다
5. 사이클을 모르면 보내지 않는다 / S4는 사양의 기본 셀 사이클을 쓴다
6. 한 셀에 두 대를 보내지 않는다(보낸 뒤 다음 판단) / 한 AGV를 두 셀에 주지 않는다
7. 같은 START가 두 번 와도 한 번만 보낸다(END 없이 재수신 → 시작 시각도 그대로)
8. 제한 시간이 지나면 풀리고, 그 작업에는 다시 보내지 않는다
9. leg 2가 이미 ready면 보내지 않는다
10. END NG면 풀리고, 재작업 START부터 다시 잰다
11. 꺼짐이면 아무것도 하지 않는다

### 6.2 `mqtt/PreStageFlowTest` (핸들러 통합, ParkReturnTest 방식: InMemoryMessageBus + MutableClock + 작은 지도)
지도: 순환로 위 교차로 `V_S1`에서 갈라지는 곁가지 도킹 `D_S1`, 쉬는 자리 `P1`·`P2`.
1. START → 정해진 시각에 `D_S1`로 `PARK-STAGE-` order(경로 끝이 `D_S1`) → 도착 → END+OK → leg 2가 그 AGV에 배정, 배정 시 출발지까지 거리 0(픽업 대기 ≈ 0)
2. BF task가 기다리는데 쉬는 AGV가 없으면, 가는 중인 선행 대기 AGV에 cancelOrder → 취소 끝 → BF task가 그 AGV에 배정 (대기 자리 복귀는 꺼진 상태로도 동작)
3. 꺼짐이면 START·END가 와도 order가 하나도 나가지 않는다(기존과 같음)
4. 선행 대기 AGV는 도킹에서 대기 시간이 지나도 home으로 가지 않는다(복귀 켜짐) / 제한 시간이 지나면 home으로 간다
5. 충전이 필요한 AGV는 고르지 않는다

(11/22 추가) 6. 가는 중에 END+OK가 오면 다른 AGV가 배정되지 않고, 도착 즉시 그 AGV가 leg 2를 받는다
7. 가는 중에 통신이 끊기면 잡아 둔 것이 풀리고 다른 AGV가 배정된다
8. order가 거절되면 잡아 둔 것이 풀리고 다른 AGV가 배정된다
9. 시간 한도(예상 도착 + 제한 시간)가 지나면 풀리고 다른 AGV가 배정된다
10. 같은 START가 MQTT로 두 번(같은 msg_id, 다른 msg_id) 와도 order 하나, 시각은 처음 START 기준
11. 운반한 AGV가 도킹에 그대로 있으면(복귀 꺼짐) 보내지 않고, 그 AGV가 leg 2를 받는다
12. 점유 켬: PARK-STAGE도 허가를 요청하고(허가가 없으면 안 보냄), 도착하면 예약을 놓은 뒤 leg 2 허가를 받는다

### 6.2b `dispatch/domain/DispatcherReservedForTest` (11/22 추가)
- 기본은 아무것도 잡지 않는다(가장 가까운 AGV) / 잡아 둔 task는 더 먼 그 AGV가 받는다(이유 NEAREST 그대로)
- 잡아 둔 AGV가 가는 중·PARK order로 제외 중이면 기다린다(`RESERVED_AGV_NOT_READY`)
- 잡아 둔 AGV를 쓸 수 없으면(격리·통신 끊김·모르는 AGV) 가장 가까운 다른 AGV가 배정된다
- 잡아 둔 AGV는 대기열에서 앞선 다른 task에 주지 않는다

### 6.3 기타
- `MasterDataParkLoaderTest` 옆에 `cellCycles` 테스트: master-data-loop에서 S1 240, S2 220, S3 600, S4 없음.
- `FmsRuntimeParkTest`처럼: 설정 꺼짐이면 `preStageEnabled()` false.
- 기존 fms 테스트 전부 그대로 통과해야 한다. 지우거나 약하게 바꾸지 않는다.

## 7. 안전 규칙 대응

| 규칙 | 어떻게 지키나 |
| --- | --- |
| 기다리는 자리는 도킹 곁가지뿐 | 목적지는 그 셀의 도킹 노드 하나. 경로가 도킹에서 끝난다. 점유가 켜져 있으면 기존 PARK order처럼 점유 허가를 거친다(교차로 정차 금지·고리조건은 기존 점유 관리 그대로) |
| 선행 대기 AGV도 일 없는 AGV | 도착 뒤에는 PARK order가 닫혀 일반 쉬는 AGV로 배차된다. 가는 중에는 기존 `preemptParking`이 끊는다 |
| 제한 시간 | 예상 끝 + 60초. 풀린 뒤 대기 자리 복귀 규칙을 따른다 |
| 충전·재배정·통신 끊김 AGV 제외 | `freeForIdleMove`(지금 복귀 조건과 같은 검사) |
| 꺼짐이면 동작 같음 | 정책을 붙이지 않으면 새 코드는 모두 건너뛴다. `preemptParking` 조건도 둘 다 꺼짐이면 지금과 같다 |

## 8. 문서 변경안 (이번에 반영하지 않음)

1. 운영 기준 시트(`settings.json`, 두 폴더 모두) 행 추가안: `선행 대기`(꺼짐), `선행 대기 여유`(10초), `선행 대기 제한 시간`(60초). 효과 확인 뒤 팀 결정.
2. `docs/design/agv-order-execution.md` 26행: `PARK-STAGE-{cell}-{agv}-{ms}-{seq}` = 셀 작업이 끝나기 전 도킹으로 미리 가는 order. 접두어가 `PARK-`라 OnTrack은 복귀 중 AGV와 같이 센다.
3. `fms/README.md` 환경변수 표에 3개 추가.

## 9. 효과 측정 계획 (재리허설)

- 조건: run2와 같은 지도(master-data-loop)·같은 계획·같은 AGV 수. 바꾸는 것은 `FMS_PRESTAGE_ENABLED=true` 하나. 30분.
- 비교할 값(run2 대비): 셀 유휴(그중 2구간 AGV 기다림), leg 2 픽업 대기(END+OK → leg 2 TO_DROPOFF), NO_CELL 시간, M5 정지 횟수.
- 유지할 값: 교착·역주행·겹침 0.
- 추가로 볼 값: 선행 대기 order 수, 그중 그 AGV가 leg 2를 받은 수, 다른 AGV가 받은 수(로그), 제한 시간으로 푼 수, "도착 − END" 분포(여유 기본값 조정용).
- 분석·감시 도구(11/22 준비 끝): `wt-rehearsal\backend\build\rehearsal\`의 `run2\analysis\`, `run2\analysis-full\`, 그리고 감시 스크립트가 있는 `rehearsal\` 바로 아래 파일을 **복사**했다. 위치는 `backend/build/rehearsal/from-run2/`(git에 안 들어감). 원본은 고치지 않았다. 사용법은 그 폴더의 `README.md`.
  - 비밀값 파일(`admin-password.txt`, `cookies.txt`)과 녹화 파일은 복사하지 않았다.
  - 녹화 크기 바로잡음(11/22 확인): run2 전체 녹화는 **155,468,541 B(148.3 MiB), 251,349줄**이다(증거 폴더 MANIFEST와 크기·줄 수·sha256 일치). 84,008,763 B는 13:56까지 자른 스냅샷이다. 예전 메모의 "230 MB"는 두 스냅샷을 더한 값이라 틀렸다.
- **실제 run2 녹화로 확인(11/22):** 증거 폴더의 `mqtt.jsonl`을 읽기만 했다(복사 안 함). 원본 `analyze_orig.py`, 새 `analyze.py`, watch3 방식(Tail로 조각 읽기)의 결과가 **19개 항목 모두 같다**. 셋 다 251,265개 메시지(시작 시각 뒤, payload 있는 줄)를 셌다.
  - 시간·메모리: 원본 1.9 s / 17.7 MB, 새 analyze.py 1.8 s / 17.6 MB, watch3 방식 2.2 s / 70.1 MB(8 MB씩 읽을 때). 64 MB씩 읽으면 420 MB까지 올라가서 8 MB로 낮췄다(D20).
- 감시: `watch3.py`(새 파일). `watch2.sh`·`watch.sh`는 이것을 부르게 바꿨다(원본은 `*_orig.sh`).
  - 한 프로세스로 계속 떠 있다. 읽은 위치(byte offset)를 기억해 새 줄만 읽고, 분석 상태는 메모리에 둔다. 끝이 잘린 줄은 다음 주기에 읽는다.
  - 위치·상태는 체크포인트(`<jsonl>.watch.pkl`)로 남겨, 감시를 다시 켜도 이어 읽는다. 파일이 줄면(새 녹화) 처음부터 다시 센다.
  - 한 주기에 읽은 바이트와 걸린 ms를 줄 끝에 찍는다(감시 부하 확인용). `stage=`, `leg2=`, `atDock=`로 선행 대기를 센다.
- 사후 분석: `analyze.py`는 집계를 `rehearsal_state.py`로 옮긴 껍데기다. 출력은 원본(`analyze_orig.py`)과 같다(시험으로 확인). `dispatch_analysis_full.py` 복사본은 시작 시각을 세 번째 인자로 받는다. AGV 상태 분류에 "도킹으로 선행 대기 이동"을 따로 둔다.
- 시험: `test_watch3.py` 14개(11/22 통과). 원본과 같은 결과인지, 잘린 줄·한글이 끊긴 줄, 한 번에 읽는 양 제한, 파일이 줄었을 때, 체크포인트 이어 읽기, 녹화 멈춤 한 번만 알림을 본다.

## 10. 남은 위험·질문

- R1 이동 시간을 짧게 잡는다(D4). 늦게 닿으면 leg 2가 그 AGV 도착까지 기다린다(§3.1-5). 그 대기가 길어지면 이득이 줄어든다. 여유 20초로 시작하고 재리허설 값으로 조정한다.
- R5 잡아 두기는 컴파일·실행 전이다. "측정 끝" 뒤 fms 테스트 전체를 돌려야 한다.
- R2 선행 대기로 BF 쪽 쉬는 AGV가 줄어 leg 1 픽업이 늦어질 수 있다. 보내는 때를 "끝나기 직전"으로 좁혀 줄인다. 재리허설에서 leg 1 픽업 대기도 같이 본다.
- R3 FMS가 셀 작업 중에 재시작하면 START를 모르므로 그 작업은 선행 대기를 하지 않는다(안전 쪽).
- R4 복귀 중 끊기로 멈춘 위치는 기존 PARK 취소와 같다. 새 위험은 없다(가정).

## 11. 진행 상황

- [x] 워크트리·브랜치 생성(origin/main 4a44cff, 추적 해제)
- [x] 지금 동작 확인(§2)
- [x] 계획 OK 받기(11/22)
- [x] 테스트 작성(§6, 커밋 c32f163) → 코드 작성 → 커밋
- [x] 추가 통합 테스트(10~12)와 구현 중 결정(D8~D17) 기록
- [x] 재리허설 분석·감시 도구 복사와 증분 감시(watch3.py) — Python 시험 14개 통과(11/22)
- [x] fms 테스트 전체 실행(11/22, "FMS 테스트 시작" 뒤): **644개 중 통과 639, 실패 0, 오류 0, 건너뜀 5**. 첫 실행에서 통과, 고친 것 없음.
  - 명령: `fms\` 에서 `gradlew.bat test --no-daemon` (JAVA_HOME=`C:\study\jdks\temurin-21`, GRADLE_USER_HOME=`C:\study\gradle-home`, TEMP=`fms\build\tmp-test`). 120초.
  - 새 테스트 52개 모두 통과: PreStagePolicyTest 25, DispatcherReservedForTest 8, PreStageFlowTest 12, MasterDataCellCycleTest 4, FmsRuntimePreStageTest 3.
  - 건너뜀 5개는 원래부터: 환경 변수 조건 4개(FMS_E2E_MQTT_URL 2, FMS_REDIS_URL 1, FMS_INFLIGHT_RESTART_CONTAINER 1), `@Disabled` 1개(TrafficBodyFlowTest, 알려진 한계).
  - 기존 테스트 변경 없음(`git diff --stat 4a44cff -- fms/src/test` = 새 파일 5개, 삭제 0줄).
  - 실행 전 확인: 다른 gradle 데몬(PID 10076)이 떠 있었지만 놀고 있었다(5초간 CPU 0.08초, 작업 프로세스 없음). 섞이지 않게 `--no-daemon`. 그 데몬과 실행 중인 앱(fms.jar·backend jar)은 건드리지 않았다.
- [x] 11/22 17:44 --rerun 재실행: 644개 중 통과 639 / 실패 0 / 건너뜀 5(환경변수 필요 4, @Disabled 1), 새 테스트 52개 모두 통과. 로그 build/test-run-2.log(커밋 안 함)
- [ ] 재리허설(§9): 설정을 켜고 30분, run2와 비교

