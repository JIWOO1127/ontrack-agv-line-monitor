# 생산 시뮬레이터 (T3-18) — 코어(P1)

투입 계획대로 차를 한 대씩 넣어 `IN → M1~M5 → BF → 셀 → Q1~Q3 → OUT` 으로 흘리고, 셀·검사에서 판정(OK/NG)을 낸다. 실제 공장 설비를 대신한다. 근거: `docs/plan/T3-18.md` §2, `docs/design/interface.md` §3.1·3.3~3.5.

**지금 되는 것은 코어뿐이다(계획서 P1).** OPC UA 출력(P2)과 MQTT 구독(`plan/released`, `fms/task`)은 아직 없다. 시험은 `--dry-run` 과 단위 테스트로 한다.

## 실행

Python 3.11 이상.

```bash
cd simulators
python -m production --dry-run --spec CARGO --qty 2       # 브로커 없이 흐름과 "DAS 가 만들 메시지"를 출력
python -m unittest discover -s . -v                        # 시험 (저장소 루트에서는 -s simulators)
```

| 옵션 | 뜻 |
|---|---|
| `--spec`, `--qty` | CARGO·PASSENGER·WAV·CHASSIS, 대수 |
| `--seed` | 같은 seed 면 같은 결과 |
| `--ng-rate` | 판정(셀·Q1~Q3)이 NG 일 확률 0~1. 기본 0 |
| `--pickup-delay`, `--transit` | 가짜 AGV 가 BF 에서 싣기까지, 내려놓기까지 걸리는 초 |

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
- **키트**: 셀 시작 때 `per_vehicle` 개를 쓰고 `equip/{장비}/event` `KIT_CONSUMED` 를 낸다. **재고가 0 이어도 멈추지 않는다**(부품 AGV 공급이 FMS 쪽에 아직 없다).
- **S1 셀**: 실물 PLC 연결(11/17) 전이라 시뮬레이터가 `S1-PLC1` 상태도 대신 낸다(계획서 §2.3).

## 코드

| 파일 | 역할 |
|---|---|
| `factory.py` | 코어. `tick(dt)`(가짜 시계), `apply_plan`, `agv_picked_up`, `agv_delivered`, `drain()` |
| `events.py` | 코어가 내는 사건(도메인). MQTT·OPC UA 를 모른다 |
| `contract.py` | 사건 → 계약 메시지(`vehicle/event`, `line/*/status`, `equip/*/status`·`event`). 설비 DAS 가 만들 모양을 보여 주는 용도 |
| `dryrun.py` | 브로커 없이 코어와 가짜 AGV 를 돌리는 도구 |

## 시험할 때 주의

- 차량 번호(`PV5-YYMMDD-NNNN`)는 시작할 때마다 `0001` 부터 다시 센다. **FMS 를 켜 둔 채 생산 시뮬레이터만 다시 띄우면** FMS 가 이전 실행의 같은 번호 차량을 기억하고 있어 새 차량이 연결되지 않는다(작업이 `PLANNED` 에서 멈춘다). 다시 시험할 때는 FMS 도 같이 다시 켠다. 운영에서는 하루 동안 번호가 겹치지 않는다.

## 아직 없는 것 / 정할 것

| 항목 | 상태 |
|---|---|
| OPC UA 서버(P2) | 없음. 노드 이름(`OnTrackFactory/...`)을 서지우님과 확정해야 한다 |
| `plan/released`·`fms/task` 구독 | 없음. `fms/task` 의 `TO_DROPOFF`(실음)·`COMPLETED`(내림)로 위 두 호출을 하게 연결할 예정(plan §6.2 A안, interface.md §2 구독자 표에 추가 필요) |
| NG·고장 확률 값 | 기준정보에 값이 없다. `--ng-rate` 로 시험하고, 고장(FAULT·RECOVER) 주입(S14)은 아직 |
| 결품(키트 0 이면 셀 정지) | 아직 |
| `KIT_CONSUMED` 필드 | 계약에 필드가 없어 `body_no`, `kit_code`, `stock` 을 추가 필드로 넣었다. 확정 필요 |
