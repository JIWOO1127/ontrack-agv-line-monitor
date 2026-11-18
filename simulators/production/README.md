# 생산 시뮬레이터 (T3-18) — 코어 + OPC UA 출력 + MQTT 입력

투입 계획대로 차를 한 대씩 넣어 `IN → M1~M5 → BF → 셀 → Q1~Q3 → OUT` 으로 흘리고, 셀·검사에서 판정(OK/NG)을 낸다. 실제 공장 설비를 대신한다. 근거: `docs/plan/T3-18.md` §2, `docs/design/interface.md` §3.1·3.3~3.5.

**기본 출력은 OPC UA다.** 계획·FMS 픽업/배송 결과와 두 실물 status를 MQTT로 구독하고, 설비/라인 Snapshot과 사건 버퍼를 OPC UA로 제공한다. DAS(T3-9)가 이를 MQTT로 변환한다. `--output mqtt`는 명시적으로 선택하는 임시 직접 출력이며 DAS와 동시에 같은 토픽을 발행하지 않는다. 실제 Node-RED/실물 장비 공동 시험은 아직 하지 않았다.

## DAS에 전달할 현행 출력 명세

Confluence 「가상데이터 생성」 하단 명세는 [시뮬레이터 출력 명세](../../docs/design/simulator-output.md)로 이관했다. 공정/설비/재고 전체 목록, 실제 NodeId, 사건 필드, AGV MQTT 출력과 QoS를 이 문서에서 확인한다.

- 변수 주소는 실제 NodeId 기준: `ns=<idx>;s=Equip.S2-EQ1.Snapshot`. `OnTrackFactory`는 Browse 루트이고 변수 식별자 접두사가 아니다.
- `Factory.OutCount`/`Factory.SimTime`은 선택 점검용이며 DAS가 MQTT로 발행하지 않는다. 출고 처리는 기존 OUT END 사건을 사용한다.
- AGV state는 VDA 5050 2.1.0 §6.2에 따라 QoS0, connection은 QoS1이다. 전체 QoS1 문구의 예외는 PM 계약 수정 대상이다.
- 기존 [노드 연결 시험 안내](../../docs/design/opcua-state-preview.md)는 실행/시험 방법을 제공한다. 정식 MQTT 계약과 개인 ontrack-test 토픽은 구분한다.

## 실물 PLC·인버터 가상 출력 제거

실물 없이 시연할 때는 생산·실물 수집을 종료하고 두 실물 status(S1-PLC1/Q-CV1)의 retained를 정리하거나 개인 비영속 브로커를 재시작한 뒤 생산도 재시작한다. 과거 retained를 한 번 받은 채 두면 새 수신이 없을 때 5초 뒤 해당 구역이 계속 동결된다. 영속 브로커는 재시작만으로 retained가 지워지지 않으므로 별도 정리가 필요하다. [로컬 초기화 안내](../../tools/local/README.md)도 해당 PC의 비영속 브로커 종료를 전제로 한다.

`S1-PLC1`과 `Q-CV1`은 생산 코어의 가상 설비 목록에서 제외한다. **--output mqtt의 초기/주기/작업 중 상태와 사건에도 포함되지 않는다.** 이 두 실물 ID의 --fault 예약/직접 가상 고장 주입은 거절한다. OPC UA·미리보기·dry-run도 실물 설비 상태/사건을 생성하지 않는다. 다시 켜는 옵션은 없다. 공통 기준정보의 실물 정의는 DAS/화면용으로 유지한다.

실물 PLC/인버터 상태는 실제 DAS만 발행한다. S1-EQ1/EQ2 및 Q1~Q3 가상 설비는 기존대로 출력한다. 11/18 PM 확정으로 S1-PLC1은 S1만, Q-CV1은 Q1~Q3만 동결·복구하는 입력이다. STOP/FAULT 또는 유효 수신 후 5초 단절 시 해당 구역만 정지하고 RUN 복구 시 잔여 시간부터 재개한다. 미수신은 정상, S1 IDLE도 정상이다. [실물 입력 계약](../../docs/design/physical-production-input.md)을 따른다. 배차·재배정은 FMS 담당이며 실물 ID를 가상 출력하지 않는다. 예전에 브로커에 남은 retained 상태는 이 코드 수정으로 자동 삭제하지 않는다. 실물 DAS가 최신 값을 발행하는지 확인한다.

생산 시뮬레이터와 DAS가 같은 가상 설비 토픽을 중복 발행하면 안 된다는 기존 원칙은 유지한다. 재생기(tools/replay)의 별도 fixture 발행 정책은 이 변경의 대상이 아니다.

이 수정 검증: 전체 simulators 158개 PASS, 실패/건너뜀 0(Windows/Python 3.14.7, 로컬 Mosquitto 2.1.2, asyncua 2.1.0). 신규 4개는 초기/주기 MQTT, 가상 S1 작업·완료, snapshot/사건 제외, 실물 ID의 고장 주입 거절을 확인한다. 실물 PLC/인버터/팀 DAS 연결은 NOT_RUN이다.

## 역할 경계 (Stage3-2 확정)

시뮬레이터는 실제 설비라고 가정한 가상 설비 동작·상태를 출력한다. 배차·목적지 선택·재배정·실물 상태 판단은 FMS 책임이다. 실물 PLC/인버터 status를 구독하거나 그 상태로 가상 S1/검사를 정지시키지 않는다. FMS 배송 결과 전에는 BF/셀에서 임의로 차량을 운송하지 않는다. 공정 cycle/점유/판정/가상 고장 재현은 가상 설비 자신의 동작이다. [최신 합의와 검증](../../docs/plan/T3-18-stage3-2.md)을 따른다.

## 실행

Python 3.11 이상을 목표로 한다. 현재 로컬 검증은 Python 3.14.7이며 3.11 검증은 아직 수행하지 않았다.

```bash
pip install -r simulators/requirements.txt -r simulators/requirements-opcua.txt
cd simulators
python -m production --dry-run --spec CARGO --qty 2       # 브로커 없이 흐름과 "DAS 가 만들 메시지"를 출력
python -m production --output opcua --host localhost --port 1883  # MQTT 입력 → OPC UA 출력
python -m production --host localhost --port 1883 --fault S2-EQ1@120+300   # 고장 시연
python -m unittest discover -s . -v                        # 시험 (저장소 루트에서는 -s simulators)
```

| 옵션 | 뜻 |
|---|---|
| `--spec`, `--qty` | CARGO·PASSENGER·WAV·CHASSIS, 대수 |
| `--seed` | 같은 seed 면 같은 결과 |
| `--ng-rate` | 판정(셀·Q1~Q3)이 NG 일 확률 0~1. 기본 0 |
| `--pickup-delay`, `--transit` | (dry-run) 가짜 AGV 가 BF 에서 싣기까지, 내려놓기까지 걸리는 초 |
| `--host`, `--port`, `--time-scale` | MQTT 실행: 브로커(기본 `localhost:1883`), 공정 시간 배속(설비 상태 재전송과 메시지 `ts` 는 실제 시각 그대로) |
| `--fault`, `--supply`, `--stock`, `--enforce-stock` | 고장·결품 시연(위) |

## 규칙 (값은 모두 기준정보)

- **공정 순서·시간**: 구역 시트의 `cycle_sec`(M1~M5, Q1~Q3 각 124초, S1 240·S2 220·S3 600초). S4 는 들어온 사양의 기본 셀과 같은 시간. 코드에 숫자를 적지 않는다.
- **투입**: 첫 차는 바로, 이후 **택트(운영 기준 124초)마다** 한 대. IN 이 비어 있어야 하고, `planned_start` 가 있으면 그 시각 전에는 넣지 않는다. 순서는 priority 내림차순 → planned_start → seq.
- **같은 `plan_id`**: 같거나 오래된 version 은 무시(중복 투입 없음). 새 version 은 아직 투입하지 않은 유닛만 바꾼다.
- **이벤트(계약 §3.5)**: `BODY_REGISTERED`(IN 에서 한 번) 뒤 공정마다 `ARRIVE → START → END`. `BF`·`OUT` 은 `ARRIVE → END`. `result` 는 판정이 있는 공정(셀, Q1~Q3)의 `END` 에만. **NG 면 같은 공정에서 `START → END` 를 다시**(ARRIVE 없음).
- **NG 사유 코드**: 셀 `NG01`, Q1 `NG05`, Q2 `NG06`, Q3 `NG07`(기준정보 공통 코드).
- **BF 2칸**: 다 차면 M5 가 못 비워 `line/M5/status` 가 `BLOCKED`(사유 "물류(BF 만차)"), AGV 가 한 대 실어 가면 풀린다.
- **AGV 와 맞물리는 곳**(코어의 두 호출. 운영에서는 `fms/task` 가 이 호출이 된다):
  - `agv_picked_up(body_no, leg)`: leg 1 = BF 에서 실음(`BF END`, 칸이 빔), leg 2 = 셀에서 실음(셀이 빔).
  - `agv_delivered(body_no, zone)`: 셀(CHASSIS 는 Q1)에 내림 → 그 공정이 `ARRIVE`·`START`.
  - 셀 판정이 OK 로 끝난 차는 AGV 가 실어 갈 때까지 셀에 그대로 있다.
  - 내릴 공정(Q1 등)이 이미 차 있으면 거절하지 않고 **입구에서 기다렸다가 자리가 나면 들어간다.** FMS 는 다음 공정의 점유를 모른 채 셀 판정 OK 만으로 두 번째 구간을 내보내므로, 두 번째 구간이 겹치면 실제로 생기는 일이다(FMS·실제 AGV 통합 시험에서 발견). 이때 AGV 는 FMS 에 이미 `COMPLETED` 로 보고된 뒤라 쉬는 것으로 보이지만, 현실에서는 내려놓을 때까지 대기해야 한다 → FMS 에 "다음 공정 가득" 입력이 없는 한계로 남긴다.
- **키트**: 셀 시작 때 per_vehicle 개를 쓰고 KIT_CONSUMED를 낸다. KIT_SUPPLY COMPLETED의 to_station·kit_code·qty를 검증해 재고를 늘리고 KIT_SUPPLIED를 낸다. 별도 활성화 옵션은 없다. 기본은 재고가 0이어도 멈추지 않으며 결품 대기는 --enforce-stock을 사용한다. [실제 FMS 필드·멱등 처리](../../docs/design/kit-supply.md)를 따른다.
- **결품(`--enforce-stock`)**: 켜면 재고가 없는 셀은 `ARRIVE` 만 하고 `START` 하지 못한 채 키트가 공급될 때까지 기다린다(NG 재작업은 키트를 다시 쓰지 않는다). 공급은 `--supply S2:KIT-S2@600+5` 처럼 시연 옵션으로 한다. 처음 재고는 `--stock S2:KIT-S2=0`. S4 의 패신저·WAV 는 기준정보상 재고 0 으로 시작하므로 공급이 없으면 계속 기다린다.
- **고장(`--fault S2-EQ1@120+300`)**: 설비가 `FAULT` 가 되면 `equip/{장비}/event` `FAULT`(`alarm_code`)와 `equip/{장비}/status` `FAULT` 가 나가고, 그 공정은 복구될 때까지 작업 시간이 멈췄다가 남은 시간만큼 이어진다(`RECOVER` 이벤트). 메인 라인(M1~M5) 고장은 `line/{구역}/status` 를 `STOP`(사유 "설비")으로 낸다. FMS 는 셀 장비 ID 앞부분(`S2-EQ1` → S2)으로 셀을 알아, 고장 난 기본 셀 대신 넘침 셀로 돌린다(`REASSIGN_CELL_FAULT`).
- **라인 상태**: `line/{구역}/status` 는 BF(점유 칸 수)와 M1~M5 를 낸다.
- **실물과 분리**: S1-PLC1·Q-CV1의 상태/계측 수집은 DAS, 운송 판단은 FMS 담당이다. 생산 시뮬레이터는 이를 구독하지 않고 계획/FMS 결과로만 가상 설비를 진행한다. OPC UA는 실물 PLC/인버터 노드를 만들지 않는다. S1-EQ1/EQ2 Snapshot은 계속 제공하며 DAS의 실물 필드 합치기를 코어에 되먹임하지 않는다.

## 코드

| 파일 | 역할 |
|---|---|
| `factory.py` | 코어. `tick(dt)`(가짜 시계), `apply_plan`, `agv_picked_up`, `agv_delivered`, `drain()` |
| `events.py` | 코어가 내는 사건(도메인). MQTT·OPC UA 를 모른다 |
| `contract.py` | 사건 → 계약 메시지(`vehicle/event`, `line/*/status`, `equip/*/status`·`event`). 설비 DAS 가 만들 모양을 보여 주는 용도 |
| `node.py`, `app.py` | MQTT 메시지 처리(판단)와 paho 연결. `plan/released`·`fms/task` 구독, 설비·라인 상태 1초 재전송 |
| `options.py` | 고장·공급·재고 시연 옵션 |
| `dryrun.py` | 브로커 없이 코어와 가짜 AGV 를 돌리는 도구 |

## 시험할 때 주의

- 차량 번호(`PV5-YYMMDD-NNNN`)는 시작할 때마다 `0001` 부터 다시 센다. **FMS 를 켜 둔 채 생산 시뮬레이터만 다시 띄우면** FMS 가 이전 실행의 같은 번호 차량을 기억하고 있어 새 차량이 연결되지 않는다(작업이 `PLANNED` 에서 멈춘다). 다시 시험할 때는 FMS 도 같이 다시 켠다. 운영에서는 하루 동안 번호가 겹치지 않는다.

## 아직 없는 것 / 정할 것

| 항목 | 상태 |
|---|---|
| OPC UA 서버/runner | Stage3 구현. T3-41 v2 Snapshot/사건 배열을 제공. 실제 Node-RED 공동 시험은 대기 |
| `plan/released`·`fms/task` 구독 | 됨. `TO_DROPOFF`(실음)·`COMPLETED`(내림)로 위 두 호출을 한다(plan §6.2 A안). `interface.md` §2 구독자 표에 "생산 시뮬레이터" 를 더하는 PR 이 필요하다 |
| NG·고장 확률 값 | 기준정보에 값이 없다. NG 는 `--ng-rate`, 고장은 `--fault` 예약으로만(확률로 자동 고장은 없다) |
| 키트 공급 | KIT_SUPPLY COMPLETED 수신 보충 및 기존 --supply 지원. FMS #86의 작업 생성·배정과 실제 프로세스 공동 시험은 별도 |
| `KIT_CONSUMED`·`FAULT`·`RECOVER` 필드 | 계약에 필드가 없어 `KIT_CONSUMED` 는 `body_no`, `kit_code`, `stock`, `FAULT` 는 `alarm_code`(값은 임시로 `EQ_FAULT`)를 추가 필드로 넣었다. 고장 시 `line/{M구역}/status STOP` 도 계약에 없다. 확정 필요 |


## T3-18 인계 후 1단계 보완 (2026-11-17)

- IN~M5의 설비 고장은 메인라인 전체 공정 시간·신규 차량 등록·구역 이동을 동결한다. 택트 누적도 동결하며, 모든 메인 고장이 해제되면 남은 시간부터 진행한다. BF에서 이미 대기 중인 차량의 AGV 픽업, 조립 셀, 검사 공정은 독립적으로 진행한다.
- 고장 설비는 FAULT, 같은 셀 또는 메인라인의 고장 영향으로 멈춘 정상 설비는 STOP으로 표시한다. 고장 영향이 없고 작업하지 않는 설비는 IDLE이다.
- IDLE은 비점유를 뜻하지 않는다. 완료 후 픽업 대기·결품 대기의 current_body_no는 유지하고 실제 픽업 후 비운다.
- 임시 MQTT 모드의 status는 QoS1/retained=true, event는 QoS1/retained=false다. 이는 Stage1 당시 결과다. 현재 OPC UA 모드는 아래 Stage3를 따른다.
- 사용자 확정: 조립은 셀 전체 cycle_sec 하나로 진행한다. EQ1/EQ2는 설비별 상태 가시화 대상이며 개별 타이머·시간 배분·순차 단계는 필요 없다. 정상 작업 중 두 설비가 함께 RUN이어도 허용한다.
- T3-41 DAS 매핑 초안에 메인 대표 설비 상태 출력 제안이 있으므로 출력 대상 정책은 그 계약 확정 시 정리한다. 실물 PLC/인버터 연동과 출력 원천 분리는 후속 단계다.

검증: 인계 기준 91개 통과 → 보완 후 100개 통과. Python unittest로 가상 코어·메시지 처리만 검증했다. 네 사양 출고, NG 포함 동일 seed/입력 사건 재현, 메인 정지/복구·독립 셀/검사, 상태 retained 규약을 확인했다. 실제 FMS·브로커·OPC UA·DAS 연동은 이번 단계 NOT_RUN.


## 설비별 OPC UA 상태 연결 시험 (stage2)

실행 가능한 별도 미리보기 서버와 읽기 도구를 추가했다. [설치·실행·NodeId 표](../../docs/design/opcua-state-preview.md)를 따른다. T3-41 v2의 설비별 Snapshot+rev, 라인·키트 재고와 시험용 사건 문자열 배열을 제공하며, 가짜 AGV와 시험 계획을 사용한다. MQTT 입력·실물 상태 연동·Node-RED 공동 시험은 아직 없다. 기본 `--output opcua`는 Stage3의 실제 MQTT 입력 경로다. 미리보기와 구분한다.


## Stage3 실행·검증

[Stage3 실행 가이드](../../docs/plan/T3-18-stage3.md)는 초기 구현 기록이며, 실물 상태 입력/동결/standalone 정책은 폐기했다. 현재 역할과 검증은 [Stage3-2](../../docs/plan/T3-18-stage3-2.md)를 따른다. 실제 팀 FMS·Node-RED·PLC·인버터 공동 시험과 로컬 소켓 시험을 구분한다.
