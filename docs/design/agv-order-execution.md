# AGV order 실행·통신 복귀 연동 (2026-11-18)

T3-18 시뮬레이터 구현 기준. FMS가 확정한 통신 복구, base/horizon, 단일 BODY pick/drop 정책을 구현한다. FMS의 배차·교차 구간 예약·S4 선택·task 상태 결정은 시뮬레이터가 수행하지 않는다. `interface.md`에 통합할 때 이 문서를 참고한다.

기준: [VDA 5050 2.1.0](https://github.com/VDA5050/VDA5050/blob/2.1.0/VDA5050_EN.md). 전체 VDA 기능이 아니라 아래 범위만 지원한다. 토픽·출력 QoS는 기존과 같다: `uagv/v2/ontrack/{agv_id}/order`, `instantActions`, `state`(QoS 0, retain false), `connection`(QoS 1, retain true).

## FMS 연동 실행

저장소 루트에서 PowerShell:

```powershell
$env:PYTHONPATH = "$PWD\simulators"
python -m agv --host localhost --port 1883 --handling-mode explicit
```

통신 단절·동일 프로세스 복귀 시험:

```powershell
python -m agv --host localhost --port 1883 --handling-mode explicit --drop AGV-B01@30 --recover AGV-B01@45
```

30·45초는 프로그램 시작 후 실제 시간이다. `--time-scale`은 이동·취급 시간을 조정하며 주기 state는 실제 시간 1초 간격이다. 상태 변경 시에도 발행한다. `--dwell-sec`은 pick/drop 각각의 취급 시간(기본 5초)이다.

### FMS가 task 없이 보내는 order (T3-92)

- `CHG-{agv}-{ms}-{seq}`: 충전소로 가는 order(T3-44). `PARK-{agv}-{ms}-{seq}`: AGV가 자기 대기 자리(AGV 시트 home_station)로 가는 order. 두 경우가 같은 ID 규칙을 쓴다: 대기 시간 복귀(T3-92, 운영 기준 `대기 자리 복귀`가 켜짐일 때만), 길을 막는 쉬는 AGV 치우기(T3-42 #139, 점유가 켜졌을 때만). 한 AGV에 PARK order는 하나만 나간다. 점유가 켜져 있으면 PARK order도 점유 허가를 받는다.
- 둘 다 fms/task·fms/assignment를 내지 않는다(interface.md 변경 없음). OnTrack은 AGV state의 orderId 접두어로 구분할 수 있다(정지 위험 계산에서 복귀 중 AGV를 쉬는 AGV로 보는 수정은 별도 이슈).
- 복귀 중에 쉬는 AGV가 없어 기다리는 task가 생기면 FMS가 `PARK-` order에 cancelOrder를 보내고, 취소가 끝나 멈춘 뒤 새 task order를 보낸다(진행 중 다른 orderId는 거절되므로).

## 통신 단절·복귀·취소

1. MQTT 단절을 감지하면 이동과 취급 시간을 동결한다. 수동 `--drop`도 같은 경로를 사용한다. 일반 네트워크 고장은 MQTT 연결 해제 감지까지 지연될 수 있다.
2. 재접속해 ONLINE과 현재 State를 보고해도 이전 주문은 자동 재개하지 않는다. order 갱신과 새 order도 취소 확인 전 거절한다. 수행 주문·화물이 전혀 없는 유휴 AGV는 취소 없이 새 주문을 받을 수 있다.
3. FMS가 고유 actionId의 `cancelOrder`를 보내면 미완료 pick/drop은 FAILED가 된다. 화물은 그대로 보존한다.
4. 노드 위·취급 중이면 즉시 취소 FINISHED. 간선 중간이면 **명시적 cancel을 받은 뒤 현재 간선만 다음 노드까지 이동**, 그 노드에서 취소 FINISHED. 해당 노드의 pick/drop은 시작하지 않는다. 복귀 자체로 움직이는 것이 아니다.
5. 일시정지 상태라면 `stopPause` 전까지 간선 취소도 대기한다. 배터리 0 등으로 도착 불가능하면 FINISHED를 임의 생성하지 않는다.
6. 복귀 AGV를 다시 배차 후보로 쓸 때 FMS는 해당 cancel actionId의 FINISHED, 대상 orderId/update, driving=false, nodeStates/edgeStates 빈 배열, loads 빈 배열, 진행 중 pick 없음까지 확인한다. 취소 실패·불일치·적재 상태에서는 그 AGV를 자동 재사용하지 않는다. 통신 단절 중 다른 AGV로 재배정하는 예외는 아래 정책 A를 따른다.

동일 cancel actionId·동일 내용 재전송은 멱등이다. 취소 중 다시 통신이 끊긴 경우 복귀 후 같은 cancel을 재전송해야 현재 간선의 취소 이동을 재허용한다. `startPause`는 정지, `stopPause`는 해제다.

**5초 LOST 판정은 주기 `state` 수신 시각을 사용한다.** `connection`은 접속·종료 시 사건이며 1초 heartbeat가 아니다. 오래된 retained ONLINE이나 Last Will timestamp를 생존 시각으로 사용하지 않는다.

### FMS 재배정 정책 A (11/18 확정)

예림님 18:54 DM에 따라 머지된 PR #77 interface.md §3.9 4-1을 정본으로 사용한다. FMS가 마지막 State 수신 후 5초 끊김 판정 + 추가 10초 대기를 관리하고, 마지막 State의 loads가 비어 있으며 픽업 노드가 nodeStates에 남고 아직 픽업 전 이동 중인 조건에서만 다른 유휴 AGV로 자동 재배정한다. 이때 단절된 AGV의 cancel ACK는 기다리지 않는다. 적재 중/픽업 노드 도착/정차 중/상태 불명은 BLOCKED로 유지한다.

시뮬레이터는 15초 타이머·재배정 판단을 구현하지 않는다. 기존 AGV는 단절 감지 시 이동·취급 동결, 복귀 후 기존 주문 자동 재개 금지, 취소 전 새 주문 거절을 유지한다. 돌아온 AGV의 취소/미적재 확인 뒤에만 해당 AGV를 재사용한다. FMS는 재배정 뒤 새 AGV의 serialNumber/orderId/update로 task 진행을 판단하고, 복귀한 이전 AGV의 State를 그 시도의 완료로 사용하지 않는다.

이 정책은 단절 전 마지막 State를 사용하므로 수신 이후 실제 단절 감지 사이의 화물 변화 위험은 interface.md의 확인 사항으로 남는다. 이 문서가 실물 안전을 입증하는 것은 아니다. 수동 재배정 OnTrack→FMS 통로는 11/20 동결 뒤 후속 범위다.

## orderUpdateId·base/horizon

| 입력 | 처리 |
|---|---|
| 같은 orderId/update, 동일 nodes/edges | 상태만 재보고. 경로·액션 재실행 없음 |
| 같은 update, 다른 내용 또는 낮은 update | 거절, 기존 실행 보존 |
| 진행 중 같은 orderId, 높은 update | 기존 base 끝에서 이어붙이는 update 수락 |
| 진행 중 다른 orderId | 거절. 기존 취소 완료부터 확인 |
| 기존 released=true base 변경 | 거절. 취소 완료 후 새 orderId 필요 |
| horizon 경로·목적지 변경 또는 release | 수락. 현재 간선 진행률·기존 액션 결과 보존 |
| 복귀 후 취소 확인 전 update | 거절 |

update는 **기존 마지막 released=true 노드를 첫 노드로 하는 suffix**다. 그 앵커의 nodeId, sequenceId, actions 등 기존 내용은 같아야 한다. 과거 전체 경로를 다시 보내는 방식은 사용하지 않는다. 이후 horizon을 교체하거나 다음 구간을 확정한다. nodes 짝수·edges 홀수 sequence가 연속되고, 처음 받는 주문은 sequence=0부터 시작한다. orderUpdateId는 UInt32 정수다.

base는 연속된 true prefix여야 한다. 간선과 도착 노드의 released 값은 같아야 한다. false 간선은 진입하지 않고 마지막 확정 노드에서 대기한다. `nodeStates`·`edgeStates`는 미수행 horizon도 실제 released 값으로 보고한다. 따라서 driving=false만으로 완료 처리하지 않는다.

예: 기존 base 끝 node sequence=4이면 update nodes는 4,6,8… / edges는 5,7… 이다. 첫 node(4)는 기존 앵커 복사, 이후는 기준정보에서 계산한 새 경로다. 셀 고장 판단·S4 사용 가능 확인·BF pick 시작 전 제한은 FMS 책임이다.

같은 actionId의 입력 내용은 변경할 수 없다. horizon에서 아직 WAITING인 액션은 같은 내용으로 새 목적 노드에 옮길 수 있다. RUNNING/FINISHED/FAILED 액션의 위치는 변경할 수 없다. 이미 지난 base의 actionId를 새로운 노드에 중복 배치할 수 없다.

## HARD pick/drop 형식

order.nodes[].actions 예시(해당 노드만 발췌):

```json
{
  "nodeId": "D_BF",
  "sequenceId": 4,
  "released": true,
  "actions": [{
    "actionId": "TASK-001-pick",
    "actionType": "pick",
    "blockingType": "HARD",
    "actionParameters": [
      {"key": "loadId", "value": "BODY-001"},
      {"key": "loadType", "value": "BODY"}
    ]
  }]
}
```

sequence=4는 형식 예시다. 실제 경로의 연속 sequence를 사용한다. drop은 actionType=drop, 별도 actionId, 같은 loadId를 사용한다. pick은 BODY 또는 KIT를 지원한다. drop의 loadType은 생략하거나 실제 적재 타입을 지정한다. 간선 액션·SOFT/NONE·BODY/KIT 외 타입·추가 actionParameters는 지원하지 않는다.

| 시점 | actionStates | loads |
|---|---|---|
| 주문 수락·horizon 대기 | WAITING | 변경 없음 |
| released 노드 도착·HARD 취급 시작 | RUNNING | 변경 없음 |
| pick 취급 완료 | FINISHED | 해당 loadId 한 개 추가 |
| drop 취급 완료 | FINISHED | 해당 loadId 제거 |
| 이미 적재 중 pick / 대상 불일치 drop | FAILED + actionError | 기존 적재물 보존 |
| cancelOrder | 미완료 액션 FAILED | 기존 적재물 보존 |

실패 노드에서는 대기하며 자동 다음 공정/완료로 진행하지 않는다. 실패 시 FMS 예외 처리 후 cancel 등으로 정리한다. pause·통신 단절은 진행 시간을 동결하며 취급 완료를 생성하지 않는다. 이때 진행 액션은 RUNNING을 유지한다.

BODY 또는 KIT 화물 하나만 보유한다. [KIT 상세](agv-kit-load.md)를 따른다. 동일 주문의 동일 actionId는 재전송/update 이후에도 중복 취급하지 않는다. `actionStates`는 기존 즉시 명령과 노드 액션 결과를 함께 포함한다. 노드 actionId와 instant actionId는 충돌하면 안 된다. 완료 상태와 화물 변경은 같은 State에 반영하며, 큰 시뮬레이션 tick에서도 중간 pick 완료 상태를 건너뛰지 않고 발행한다.

FMS task 전이는 pick FINISHED + 일치하는 loadId 적재 → TO_DROPOFF, drop FINISHED + 대상 load 제거 → COMPLETED다. 시뮬레이터는 이 task를 발행하지 않는다. 생산 코어에는 기존 `ontrack/v1/fms/task` 계약으로 FMS가 발행한다.

## 호환·제한

- 새 FMS 연동은 `--handling-mode explicit`을 사용한다. 액션 없는 이동 주문도 자동 적재/하역하지 않는다.
- 기본 auto는 기존 액션 없고 전 경로 released=true인 주문에만 위치 기반 취급을 유지한다. 액션 또는 horizon이 있는 주문은 명시적 취급으로 동작한다. 이미 실행 중인 legacy 주문을 도중에 액션 방식으로 전환하지 않는다. 취소 후 새 주문을 사용한다.
- 취소/완료 뒤 orderId/update/마지막 sequence를 유지한다. 같은 로봇에 같은 orderId의 높은 update로 다시 지시할 때는 현재 노드·마지막 sequence에서 시작한다. 새로운 로봇이 처음 받는 orderId는 해당 로봇 현재 위치·sequence=0에서 시작한다.
- 이미 다른 작업으로 전환한 과거 orderId는 높은 update도 거절한다. 새 orderId로 재계획한다.
- 액션 이력·적재물·주문은 프로세스 메모리다. `--recover`는 같은 코어 메모리의 MQTT 복귀다. 프로세스 재시작 복구·영속 이력은 범위 밖이다.
- BLOCKED 및 재배정 사유/이전 AGV 기록은 FMS 정책이다. 시뮬레이터가 task 상태를 생성하지 않는다. REASSIGN_PENDING을 외부 task 상태로 추가하는 변경은 이 구현에 포함하지 않는다.

## 검증

저장소 루트에서:

```powershell
$env:PYTHONPATH = "$PWD\simulators"
python -B -m unittest agv.test_extended_orders -v
$env:MOSQUITTO_EXE = 'C:\mosquitto\mosquitto.exe' # 로컬 설치 위치에 맞춘다
python -B -m unittest agv.test_mqtt_execution -v
python -B -m unittest discover -s simulators -q
```

MQTT 시험은 임시 로컬 포트에 브로커와 테스트용 FMS peer를 띄웠다가 종료한다. 기존 DAS·실물 PLC·인버터에는 연결하지 않는다. 단절/복귀/취소/다른 AGV 인계, 브로커 재시작, S4 horizon 변경, 두 AGV 공용 구간 대기/해제, pick/drop·실패를 검사한다. 실제 FMS 담당자의 새 구현과 공동 통합 시험은 별도로 수행한다.

2026-11-18 로컬 검증: 전체 simulators **191개 PASS**(73.020초), 실패·건너뜀 0. 신규 확장 회귀 28개와 실제 MQTT 시험 5개 포함. `git diff --check` 통과. 실제 FMS 새 구현 공동 통합: NOT_RUN.

## 11/19 auto 픽업 회귀와 T3-42 연동 확인

PM 통합 시험에서 셀 하역 후 다음 BF 픽업 작업을 받는 AGV가 출발 셀의 `차체 하역·적재` 타입 때문에 새 차체를 그 자리에서 적재하는 회귀를 확인했다. 실제 BF를 실은 채 통과해 FMS가 TO_PICKUP으로 남는 원인이었다.

legacy auto는 현재 FMS의 `현재 위치 → 단일 픽업 → 최종 하역` 경로를 전제로 한다. 최종 목적지가 하역 스테이션일 때, 그 이전 경로의 **마지막 적재 가능 스테이션**(AGV 종류 일치)을 픽업으로 선택한다. 현재 기준정보의 BF·셀·키트 적재 지점은 접근 간선 하나로 연결돼 있으므로 지나가는 다른 적재 지점을 목적 픽업으로 오인하지 않는다. 출발 셀 뒤에 실제 BF/다른 셀 픽업이 있으면 출발 셀에서는 적재하지 않는다. 셀에서 곧바로 검사로 운반하는 leg2는 그 셀에서 적재한다. 충전/빈 이동에는 자동 적재하지 않는다. 복수 픽업·임의 순회는 이 추정 규칙의 지원 범위가 아니므로 명시적 HARD 액션을 사용한다. BODY/KIT 화물 ID 매핑, 메시지 필드, FMS 코드는 변경하지 않았다.

T3-42 확인:

- 기본 `--handling-mode auto`에서도 노드 HARD 액션 또는 `released=false` horizon이 하나라도 있으면 그 주문은 명시적 취급으로 실행한다. explicit CLI 강제는 필수가 아니다. horizon만 있고 pick/drop이 없는 주문은 자동 적재하지 않으므로 FMS가 원하는 취급 액션을 넣어야 한다.
- 같은 orderId·더 큰 orderUpdateId·기존 base 끝 앵커 복사·base 불변 조건을 지킨 갱신은 메시지 콜백에서 수락하고, 다음 runner tick에서 실행을 이어간다. 기본 tick은 실제 시간 0.1초다. 연결/복귀 장벽·pause·실행 중 HARD 액션은 별도 대기 조건이다.
- localhost Mosquitto, time-scale=1, tick=0.1초의 단일 회귀 측정: 주문 발행 시작→코어 위치 진행 63.371ms, 발행 시작→peer의 `driving=true` State 수신 1055.317ms. 주문 수락 ACK State는 즉시 나가지만 speed가 아직 0일 수 있고, 실제 이동 후 다음 주기 State(1초)에서 driving=true가 관측될 수 있다. 별도 직전 표본은 이동 67.830ms/State 1046.637ms였고, 앞선 전체 시험에서는 driving State 1026.784ms였다. 실제 이동 재개와 State 관측 지연을 구분하며, 이 로컬 표본을 운영 SLA로 사용하지 않는다.
- 로봇마다 독립 상태를 가지며 공유 노드·간선 점유나 충돌 회피를 내부에서 강제하지 않는다. 차체 AGV 네 대가 같은 통로로 나서는 경우(대기 자리는 D_WB·D_WB2~D_WB4로 각자 다름), D_Q1 대기, 서로 마주 오는 AGV는 같은 좌표에 겹칠 수 있다. 실제 정면 간선 중간의 좌표 중첩을 회귀 시험으로 확인했다. FMS가 base/horizon 예약과 목적 노드·대기 위치·마지막 점유 해제를 관리해야 한다. 최종 목적지/대기 자리의 용량도 교차로 예약과 별개로 다뤄야 한다.
- 구버전 e5f4e6a(#89 이전)는 MOVING/DWELL/취소 중 주문 교체를 거절했고 같은 update 재전송은 실행하지 않았다. HARD 노드 액션과 released 기반 실행을 지원하지 않았으므로 T3-42 시험에는 사용하지 않는다. 구버전 D_Q1 중첩 로그만으로 각 작업의 완료·정체 원인을 단정하지 않는다.

검증: 신규 legacy 회귀 6개를 먼저 실행해 셀 출발·다른 셀 픽업·충전 이동에서 실패(하위 사례 포함 7건)한 뒤 최소 수정했다. 전체 `python -B -m unittest discover -s simulators -q`: **228개 PASS, 117.571초**, 실패·건너뜀 0. 실제 임시 브로커에서 셀 하역→새 BF 픽업→검사 하역 State, auto horizon 확정 후 재개를 포함한다. 위치 진행 측정 구분과 기본 auto의 HARD/horizon 종단 확인을 추가한 뒤 native MQTT 시험 7개도 최종 재실행해 PASS(22.793초)했다. 실제 FMS T3-42 공동 실행과 PM의 20분 시연 재시험은 **실행하지 못함**. 기존 실행 중인 앱·PLC·인버터는 변경하지 않았다.

## 11/19 Jira TO_PICKUP 고착 제보 후속

제보 기준 main `673802f`는 위 오적재 수정 PR #103 이전이다. 수정은 main `da6b0af`에 squash 반영됐다. **실제로 AGV를 실행하는 checkout**이 이 수정을 포함하는지 확인하고 AGV 프로세스를 재시작해야 한다. 파일만 갱신해도 이미 실행 중인 Python 모듈은 교체되지 않는다. 생산 `--output mqtt`/`opcua` 선택은 AGV 픽업 판단과 별개이며 이번 수정은 생산·DAS·프론트를 변경하지 않는다.

별도 원인으로 legacy auto의 정지/출발 State가 큰 tick 안에서 덮이는 문제도 재현했다. 주기 State는 실제 1초, 기본 취급은 시뮬레이션 5초여서 5배속 취급은 실제 1초이고, 짧은 취급 또는 큰 dt에서는 정지 보고를 놓칠 수 있다. 명시적 HARD 액션은 기존 전이 캡처를 사용했지만 legacy 취급은 최종 State만 남기는 경우가 있었다.

기존 State 캡처 콜백을 legacy에도 적용해 다음 순서를 유지한다. 가상 tick 중간의 값이며 MQTT 발행은 기존 runner가 순서대로 처리한다.

1. 픽업 도착·정지(진행 중 nodeStates).
2. 적재 완료(loads 반영).
3. 적재 상태로 출발(driving=true, 다음 간선의 방향/속도).
4. 하역지 도착·정지(loads 유지, order 미완료).
5. 하역 완료(loads 제거, nodeStates/edgeStates 비움).

모든 메시지는 기존 VDA State이며 headerId가 증가한다. legacy `actionStates`는 빈 배열로 유지하고 가짜 pick/drop 액션을 만들지 않는다. 주기·QoS 0·토픽·필드, 실제 이동/취급 시간과 FMS task 발행 책임은 그대로다. 0초 취급과 한 tick에서 전체 운송이 끝나는 경우에도 전이 경계가 유지된다. QoS 0의 네트워크 유실까지 보장하는 변경은 아니다.

FMS 보완은 담당자에게 별도로 요청한다. `loads`가 있다는 이유만으로 잘못 적재한 작업을 성공으로 처리하면 기존 출발 셀 오적재를 감추므로, 현재 orderId/AGV·정확한 body_no/loadId·순번·픽업/액션 근거를 함께 확인해야 한다. HARD 주문은 대응 actionId의 FINISHED와 loads를 기준으로, legacy는 누락된 중간 보고의 정합성을 검사해 단조롭게 진행하는 정책을 FMS가 결정한다. 시뮬레이터가 task를 강제로 TO_DROPOFF/COMPLETED로 발행하지 않는다.

재시험은 고착된 이전 작업의 처리 방안을 FMS 담당과 정리한 뒤 새 계획/작업 ID로 진행한다. 로그는 orderId·orderUpdateId·headerId·lastNodeId·driving·nodeStates·loads와 fms/task 상태를 함께 수집한다. BF에서 첫 적재, source 정지→적재 출발→목적지 정지→완료, fms/task TO_DROPOFF 시 BF 감소를 각각 확인한다. 검증을 위해 기존 DB/MQTT 보존 상태를 자동 삭제하지 않는다.

신규 `agv.test_legacy_states` 4개 중 3개가 기존 코드에서 먼저 실패했다. 큰 tick의 BF 픽업·현재 셀에서 출발하는 leg2·5배속 취급·충전 빈 이동을 확인한다. native MQTT 시험은 0초 취급으로 BF→셀과 셀→Q1 전이들이 순서대로 실제 수신되는지 검사한다. 실제 Java FMS/프론트와 Jira의 계획을 재실행한 종단 시험은 **실행하지 못함**.

실행 결과: 전체 simulators **233개 PASS, 125.838초**, 실패·건너뜀 0. 출발 State의 방향 계산 순서를 정리한 뒤 최종 AGV 전체 **113개 PASS, 28.543초**(native MQTT 8개 포함)도 재확인했다. 기존 앱·DAS·실물 장비를 실행/재시작하거나 DB를 초기화하지 않았다.
