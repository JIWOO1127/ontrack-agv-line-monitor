# AGV 시뮬레이터 (T3-21)

FMS가 보낸 VDA 5050 order(`uagv/v2/ontrack/{agv_id}/order`)를 받아 기준정보 좌표·간선 길이대로 움직이고, `state`(1초 + 바뀔 때)와 `connection`(retained)을 낸다. 실제 AGV를 대신한다. 근거: `docs/plan/T3-18.md` §3, `docs/design/interface.md` §3.9.

## 출력 QoS

state는 QoS0/retained=false, connection과 Last Will은 QoS1/retained=true다. [VDA 5050 v2.1.0 §6.2](https://www.vda.de/dam/jcr:f0c9c019-1506-4dee-998a-e92723fbf025/VDA5050-V2.1.0-2025-01.pdf)에 따른 출력이며 state 코드의 QoS를 1로 변경하지 않는다. interface.md §1 전체 QoS1 규칙의 VDA 예외는 PM이 계약에 반영할 항목이다. 명령 발행 QoS는 FMS 담당과 별도 확인한다.

전체 필드·토픽: [현행 출력 명세](../../docs/design/simulator-output.md). 11/18 FMS 합의 구현: [주문 갱신·HARD 액션·통신 복귀 계약](../../docs/design/agv-order-execution.md). 부품 AGV의 auto/explicit 모드 KIT 지원은 [KIT 화물 연동](../../docs/design/agv-kit-load.md)을 따른다.

## 실행

Python 3.11 이상.

```bash
pip install -r simulators/requirements.txt          # paho-mqtt==2.2.0
cd simulators
python -m agv --host localhost --port 1883           # 차체 4대 + 부품 2대 (기준정보 AGV 시트의 행 수)
python -m unittest discover -s . -v                  # MQTT 통합 시험은 로컬 Mosquitto 설치 필요, 미설치 시 skip
python -m agv --host localhost --port 1883 --handling-mode explicit # 새 FMS pick/drop 연동
```

| 옵션 | 뜻 |
|---|---|
| `--host`, `--port` | 브로커. 기본 `localhost:1883` (환경 변수 `MQTT_HOST`, `MQTT_PORT`) |
| `--kind 차체` | 이 종류만 켠다(여러 번 가능). FMS 는 지금 차체 AGV 만 배차한다 |
| `--disable AGV-B04` | 이 AGV 는 켜지 않는다(1대 끄기). FMS 는 state 를 받은 적 없는 AGV 를 후보로 쓰지 않는다 |
| `--drop AGV-B02@30` | 켠 뒤 30초에 그 AGV 의 통신을 DISCONNECT 없이 끊는다 → state 가 멈추고 브로커가 Last Will(`CONNECTIONBROKEN`)을 낸다. FMS 는 진행 중 task 를 `BLOCKED` 로 둔다 |
| `--recover AGV-B02@45` | drop 후 같은 로봇 메모리로 복귀. 기존 주문 자동 재개 없이 FMS cancelOrder 대기 |
| `--handling-mode explicit` | 노드 pick/drop으로만 적재·하역. 기본은 explicit(T3-115). auto는 기존 무액션·전 구간 확정 주문의 위치 기반 취급 호환 |
| `--dwell-sec 5` | 싣고 내리느라 서 있는 시간(초). 기본 5 |
| `--battery 100` | 처음 배터리 % |
| `--time-scale 3` | 주행·정지 시간 배속(state 주기는 그대로) |
| `--master-data DIR` | 기준정보 폴더. 기본 `docs/design/master-data` |

## 움직임 규칙

- **대수·속도·배터리는 기준정보**: `agvs`(처음 위치 = `home_station` 의 노드, 속도 `speed_empty_mps`/`speed_loaded_mps`), `edges`(길이), `settings`(이동 소모 0.012 %p/m, 대기 0.0003 %p/s, 충전 0.1 %p/s). 행을 더하면 코드 수정 없이 대수가 는다.
- order 의 `nodes`(sequenceId 순)를 차례로 지난다. 간선 시간 = 길이 ÷ 속도(싣지 않으면 1.2, 싣고 있으면 1.0 m/s). 위치는 간선 위에서 보간한다.
- **명시적 취급**: 기본 auto에서도 HARD 액션 또는 horizon이 있는 주문은 자동으로 명시적 취급을 선택한다. `--handling-mode explicit`는 모든 주문에서 위치 기반 취급을 금지하는 강제 옵션이며 액션 주문 실행에 필수는 아니다. released 노드의 HARD pick/drop만 수행하며 WAITING/RUNNING/FINISHED/FAILED와 단일 BODY 또는 KIT loads를 보고한다.
- **legacy auto 취급**: 액션 없고 전 경로가 확정된 주문만 `현재 위치 → 단일 픽업 → 최종 하역`으로 해석한다. 최종 하역지 직전의 마지막 적재 가능 스테이션(AGV 종류 일치)에서만 자동 적재하므로 이전 하역 셀에서 새 BF 화물을 싣지 않는다. 셀→검사의 픽업이 출발 셀이면 그 셀에서 적재하며, 키트도 같은 경로 규칙을 사용한다. 목적지가 충전/대기 등 하역 스테이션이 아니면 자동 적재하지 않는다. 복수 픽업·임의 순회 경로는 HARD 액션으로 지시해야 한다.
- **완료 뒤에도 `orderId` 를 비우지 않는다.** 다음 order 를 받을 때까지 그대로이고 `nodeStates`·`edgeStates` 만 비운다(FMS 의 COMPLETED 판정과 맞춤).
- **같은 `(orderId, orderUpdateId)`**의 동일 내용 재전송은 재실행하지 않는다. 진행 중 높은 update는 기존 base 끝 노드를 앵커로 horizon을 교체·확정한다. released=false 간선 진입 금지, 마지막 base 노드에서 대기한다. [갱신 형식](../../docs/design/agv-order-execution.md)을 따른다.
- **거절**: 없는 노드·없는 간선·현재 위치와 다른 시작 노드·배터리 0 → `state.errors` 에 `orderError`/`batteryError`(WARNING)를 넣고 10초 뒤 지운다. 상태는 바뀌지 않는다.
- 충전: `station_type` 이 "충전"인 노드에 서 있으면 배터리만 올린다(충전 판단은 FMS 몫).
- `fms/task` 를 구독해 `task_id → body_no` 를 알면 `loads[].loadId` 에 차체 번호를 쓴다(없으면 `orderId`).
- instantActions: `startPause`(일시정지), `stopPause`(재개), `cancelOrder`만. actionId별 actionStates 실행 결과를 제공한다. 기존 코드의 pause 이름 반대 동작은 VDA 2.1 의미로 정정했다.

## 한 줄 시험

```bash
docker compose exec mqtt mosquitto_sub -v -t 'uagv/v2/ontrack/#'      # 다른 터미널에서 보기
docker compose exec mqtt mosquitto_pub -q 1 -t uagv/v2/ontrack/AGV-B01/order -f order.json
```

## 가정·한계 (확인 필요)

| 항목 | 지금 | 비고 |
|---|---|---|
| 픽업 노드를 아는 법 | HARD pick/drop 노드 액션 | 기존 위치 기반 방식은 auto의 legacy 주문에 한정 |
| 정지 시간 | 기본 5초(`--dwell-sec`) | 기준정보 "상·하차 30초"는 시연에 길어 줄였다 |
| 교차로 0.5 m/s·도킹 0.2 m/s | **적용하지 않음** | FMS 의 `eta_s` 도 1.2/1.0 만 쓴다 |
| Last Will | `timestamp` 는 **접속 시각**(재접속 때마다 새로 만든다) | 본문은 접속할 때 정해지므로 끊긴 시각이 아니라 접속한 시각이다. OnTrack 은 아직 connection 을 구독하지 않는다 |
| 수행 중 order 갱신 | 같은 orderId, 높은 update, base 불변의 suffix stitching | 다른 order/base 변경은 취소 완료 후 새 orderId |
| 통신 끊김 뒤 복구 | MQTT 단절 감지 시 이동·취급 동결. 재접속 후 cancel 대기 | `--drop`/`--recover`로 시험. 프로세스 재시작은 다른 세션 |


## T3-43 FMS instantActions 연동

상세 요청/ACK·재배정 조건: [연동 계약](../../docs/design/agv-instant-actions.md).
취소는 orderId를 유지하고 해당 actionId의 FINISHED로 확인한다. 이동 중에는 다음 노드까지 RUNNING이다. 적재 중 취소는 loads를 보존하므로 다른 AGV에 같은 화물을 자동 재배정하지 않는다.

actionId 결과는 프로세스 메모리에만 보존하며 재시작 이후 멱등성은 보장하지 않는다. 새 기능의 회귀·실제 MQTT 시험 명령과 공동 FMS 통합 검증 범위는 [실행 계약](../../docs/design/agv-order-execution.md#검증)을 따른다.


T3-27 재할당 지원: State.orderUpdateId는 수락한 값을 보고한다. 같은 로봇 재수락은 마지막 노드 sequence를 이어 쓰고, 작업을 처음 받는 다른 로봇은 sequence=0부터 시작한다. 실제 FMS의 새 기능과 공동 통합은 별도 검증한다.

## T3-44 충전 연동 확인 (2026-11-18)

task 매핑 없이 `CHG-...` order를 받는다. 충전소 station ID(ST-CHA-*/ST-CHB-*) 자체가 아니라 기준정보의 연결 node ID(D_CHA*/D_CHB*)를 VDA order.nodes[].nodeId에 넣어야 한다. 현재 위치부터 유효한 released 경로를 주면 충전소 도착 후 IDLE/DONE 상태에서 자동 충전하고 state.batteryState.charging=true를 보고한다. 별도 startCharging 액션은 구현하지 않았으며 이동 중 충전 주문이 취소/실패하면 실제 충전소 도착을 가정하지 않는다.

충전소 도착·주문 완료 후 코어의 advance가 호출되는 동안은 network_connected=false여도 배터리가 계속 증가한다. 일반 MQTT 단절에서 runner tick이 계속 호출되면 이 동작을 따른다. 반면 CLI `--drop`은 app.run에서 해당 runner tick 자체를 생략하므로 배터리도 동결되며 `--recover` 후 다시 충전한다. 두 단절 방식을 구분해야 한다. 단절 중 MQTT state는 수신할 수 없으며, 복귀 상태에서 배터리와 charging=true를 확인한다. 충전소로 이동 중 단절되면 위치는 동결되며 복귀 후 자동 이동을 재개하지 않는다. FMS가 기존 주문 cancelOrder를 처리하고 새 경로를 보내야 한다.

따라서 FMS가 단절 즉시 충전기 예약을 반환하면, 기존 AGV가 실제로 그 충전소에 남아 있는 동안 다른 AGV에 같은 자리를 배정할 수 있다. 시뮬레이터는 물리 충전기 점유를 상호 배제하지 않는다. 위치 불명 AGV의 충전기 예약 해제·복귀 주문 취소 정책은 FMS/PM 확인 필요이며, 이번 확인에서는 동작을 임의로 바꾸지 않았다.

`cd simulators; python -m unittest agv.test_charge_integration -v`: 3개 PASS, 기준정보의 충전소 4곳을 포함한다. 실제 FMS PR #100 프로세스와 MQTT 공동 시험은 실행하지 못함. 시험 작성 초기 AgvSpec 속성명을 kind로 잘못 사용해 오류가 났고, 실제 속성 agv_kind로 수정한 뒤 통과했다.

11/19 auto 픽업 회귀 수정·교차로 연동 확인: [주문 실행 계약의 확인 결과](../../docs/design/agv-order-execution.md#1119-auto-픽업-회귀와-t3-42-연동-확인)를 따른다. AGV 간 점유·충돌 방지는 시뮬레이터가 수행하지 않는다.

11/19 Jira TO_PICKUP 고착 후속: 오적재 수정은 main `da6b0af`(#103)에 반영됐으므로 실행 checkout 갱신 후 AGV 프로세스를 재시작한다. 배속·짧은 취급에서 legacy 중간 State가 덮이는 경우에는 도착·적재·출발·하역 전이를 순서대로 캡처하는 추가 보완을 적용한다. [상세 원인·재시험 절차](../../docs/design/agv-order-execution.md#1119-jira-to_pickup-고착-제보-후속)를 따른다. legacy 액션 결과를 임의 생성하거나 FMS task를 대신 발행하지 않는다.
