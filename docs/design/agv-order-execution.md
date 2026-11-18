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
