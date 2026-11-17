# AGV 시뮬레이터 (T3-21)

FMS가 보낸 VDA 5050 order(`uagv/v2/ontrack/{agv_id}/order`)를 받아 기준정보 좌표·간선 길이대로 움직이고, `state`(1초 + 바뀔 때)와 `connection`(retained)을 낸다. 실제 AGV를 대신한다. 근거: `docs/plan/T3-18.md` §3, `docs/design/interface.md` §3.9.

## 출력 QoS

state는 QoS0/retained=false, connection과 Last Will은 QoS1/retained=true다. [VDA 5050 v2.1.0 §6.2](https://www.vda.de/dam/jcr:f0c9c019-1506-4dee-998a-e92723fbf025/VDA5050-V2.1.0-2025-01.pdf)에 따른 출력이며 state 코드의 QoS를 1로 변경하지 않는다. interface.md §1 전체 QoS1 규칙의 VDA 예외는 PM이 계약에 반영할 항목이다. 명령 발행 QoS는 FMS 담당과 별도 확인한다.

전체 필드·토픽: [현행 출력 명세](../../docs/design/simulator-output.md).

## 실행

Python 3.11 이상.

```bash
pip install -r simulators/requirements.txt          # paho-mqtt==2.2.0
cd simulators
python -m agv --host localhost --port 1883           # 차체 4대 + 부품 2대 (기준정보 AGV 시트의 행 수)
python -m unittest discover -s . -v                  # 시험 (브로커 필요 없음). 저장소 루트에서는: python -m unittest discover -s simulators -v
```

| 옵션 | 뜻 |
|---|---|
| `--host`, `--port` | 브로커. 기본 `localhost:1883` (환경 변수 `MQTT_HOST`, `MQTT_PORT`) |
| `--kind 차체` | 이 종류만 켠다(여러 번 가능). FMS 는 지금 차체 AGV 만 배차한다 |
| `--disable AGV-B04` | 이 AGV 는 켜지 않는다(1대 끄기). FMS 는 state 를 받은 적 없는 AGV 를 후보로 쓰지 않는다 |
| `--drop AGV-B02@30` | 켠 뒤 30초에 그 AGV 의 통신을 DISCONNECT 없이 끊는다 → state 가 멈추고 브로커가 Last Will(`CONNECTIONBROKEN`)을 낸다. FMS 는 진행 중 task 를 `BLOCKED` 로 둔다 |
| `--dwell-sec 5` | 싣고 내리느라 서 있는 시간(초). 기본 5 |
| `--battery 100` | 처음 배터리 % |
| `--time-scale 3` | 주행·정지 시간 배속(state 주기는 그대로) |
| `--master-data DIR` | 기준정보 폴더. 기본 `docs/design/master-data` |

## 움직임 규칙

- **대수·속도·배터리는 기준정보**: `agvs`(처음 위치 = `home_station` 의 노드, 속도 `speed_empty_mps`/`speed_loaded_mps`), `edges`(길이), `settings`(이동 소모 0.012 %p/m, 대기 0.0003 %p/s, 충전 0.1 %p/s). 행을 더하면 코드 수정 없이 대수가 는다.
- order 의 `nodes`(sequenceId 순)를 차례로 지난다. 간선 시간 = 길이 ÷ 속도(싣지 않으면 1.2, 싣고 있으면 1.0 m/s). 위치는 간선 위에서 보간한다.
- **멈춤(싣기·내리기)**: ① `station_type` 에 "적재"가 들어간 노드(BF 출구 `D_BF`, 셀 도킹 `D_S2` 등)에서 `--dwell-sec` 동안 서서 싣는다(`driving=false`, 이 동안 `loads` 는 비어 있고 끝나면 차체 1개). ② order 의 **마지막 노드**에서 서서 내린다(끝나면 `loads` 비움). 출발 노드가 적재 노드이면 출발 전에 먼저 싣는다(leg 2: `D_S2` → `D_Q1`).
- **완료 뒤에도 `orderId` 를 비우지 않는다.** 다음 order 를 받을 때까지 그대로이고 `nodeStates`·`edgeStates` 만 비운다(FMS 의 COMPLETED 판정과 맞춤).
- **같은 `(orderId, orderUpdateId)`** 재전송은 재실행하지 않는다. 취소/완료 후 현재 orderId에 높은 update를 보내면 현재 노드·sequence에서 재수락한다. 진행 중 경로 갱신은 거절한다. [세부 재할당 정책](../../docs/design/agv-instant-actions.md)을 따른다.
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
| 픽업 노드를 아는 법 | order 에 액션이 없어 **적재 스테이션 노드에서 선다**(위 규칙 ①) | FMS order 에 pick/drop 액션이 생기면 그것을 따르게 바꾼다 |
| 정지 시간 | 기본 5초(`--dwell-sec`) | 기준정보 "상·하차 30초"는 시연에 길어 줄였다 |
| 교차로 0.5 m/s·도킹 0.2 m/s | **적용하지 않음** | FMS 의 `eta_s` 도 1.2/1.0 만 쓴다 |
| Last Will | `timestamp` 는 **접속 시각**(재접속 때마다 새로 만든다) | 본문은 접속할 때 정해지므로 끊긴 시각이 아니라 접속한 시각이다. OnTrack 은 아직 connection 을 구독하지 않는다 |
| 수행 중 order 겹침/경로 이어붙이기 | 거절 | 취소/완료 후 동일 orderId의 높은 update 재수락만 지원 |
| 통신 끊김 뒤 복구 | `--drop` 한 AGV 는 다시 붙지 않는다 | 다시 켜려면 시뮬레이터를 재시작 |


## T3-43 FMS instantActions 연동

상세 요청/ACK·재배정 조건: [연동 계약](../../docs/design/agv-instant-actions.md).
취소는 orderId를 유지하고 해당 actionId의 FINISHED로 확인한다. 이동 중에는 다음 노드까지 RUNNING이다. 적재 중 취소는 loads를 보존하므로 다른 AGV에 같은 화물을 자동 재배정하지 않는다.

가상 로봇 단위·메시지 회귀 112개 PASS(전체 simulators 기준). 실제 FMS/MQTT 통합 검증은 NOT_RUN. actionId 결과는 프로세스 메모리에만 보존하며 재시작 이후 멱등성은 보장하지 않는다.


T3-27 재할당 지원: State.orderUpdateId는 수락한 값을 보고한다. 같은 로봇 재수락은 마지막 노드 sequence를 이어 쓰고, 작업을 처음 받는 다른 로봇은 sequence=0부터 시작한다. 테스트 141개 PASS, 실제 FMS/MQTT 통합은 미실행이다.
