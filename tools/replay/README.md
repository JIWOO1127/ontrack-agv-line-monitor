# 재생기 (replay)

설비 DAS와 AGV 시뮬레이터 대신 MQTT 메시지를 보내는 시험 도구다. 공유 fixture(`docs/design/fixtures/`)를 바탕으로 시나리오 파일에 적힌 대로 보낸다.
수집·실적(M8)과 화면을 앞단 프로그램 없이 끝까지 돌려 보려고 만들었다(T3-8).

보내는 토픽은 M8이 받는 4종뿐이다: `equip/*/status`, `line/*/status`, `vehicle/event`, `uagv/*/state`.

## 실행

Python 3.11 이상이 필요하다.

```bash
pip install -r tools/replay/requirements.txt     # 처음 한 번 (paho-mqtt)
docker compose up -d                             # DB와 MQTT 브로커

# 다른 터미널에서 메시지 보기
docker compose exec mqtt mosquitto_sub -t "ontrack/#" -t "uagv/#" -v

# 재생 (basic은 약 134초)
python tools/replay/replay.py tools/replay/scenarios/basic.jsonl
```

| 옵션 | 뜻 |
| --- | --- |
| `--dry-run` | 브로커 없이, 기다리지 않고 보낼 메시지를 화면에 출력 |
| `--host`, `--port` | 브로커 주소. 기본 `localhost:1883` (환경 변수 `MQTT_HOST`, `MQTT_PORT`) |
| `-v` | 1초 재전송까지 출력 |
| `--hold 30` | 마지막 줄 뒤에도 30초 동안 상태를 계속 보냄 |
| `--exclude-topic uagv/` | 이 접두어로 시작하는 토픽은 보내지 않음. 여러 번 쓸 수 있음. 빈 값은 거부 (T3-22) |
| `--now` | 다른 재생이 도는 중에 이벤트 파일을 손으로 보냄. client_id 기본 `replay-now-1`(같은 id면 브로커가 앞 연결을 끊음). 상태 토픽이 든 파일은 거부 (T3-22) |
| `--client-id` | 기본 `replay-1`, `--now`이면 `replay-now-1` |

> **AGV 시뮬레이터와 같이 쓸 때:** `basic.jsonl`, `line-stop-risk.jsonl`에는 AGV state(`uagv/...`)가 들어 있다. 시뮬레이터도 같은 토픽에 state를 보내므로 **둘을 같이 돌리면 안 된다**(토픽마다 발행자는 하나, 계약 §2). AGV 위치가 1초마다 두 값 사이를 오가고, FMS 배차도 틀어진다.
> `--exclude-topic uagv/`로 AGV state를 빼면 충돌은 없어지지만, 두 장면의 "되어야 하는 것"(정지 권고 여유 값, AGV 통신 끊김)은 장면 속 AGV 위치를 전제로 해서 맞지 않는다. 시뮬레이터와 같이 쓸 장면은 아래 `integration.jsonl`이다.

## 시나리오 쓰는 법

한 줄에 JSON 하나(JSON Lines). `#`으로 시작하는 줄은 주석이다. **바뀌는 것만 적는다.** 설비·라인 `status`와 AGV `state`는 실제 DAS처럼 재생기가 1초마다 마지막 값을 다시 보낸다(새 `msg_id`, 지금 시각).

```jsonl
# 3초에 S2-EQ1이 가동
{"at": 3, "fixture": "equip-status", "set": {"equip_id": "S2-EQ1", "state": "RUN"}}
# 같은 메시지를 다시 보낼 수 있게 이름을 붙임
{"at": 63, "fixture": "vehicle-event-step", "set": {"body_no": "PV5-{yymmdd}-0001", "step_id": "S2", "phase": "END", "result": "OK"}, "label": "dup"}
{"at": 64, "resend": "dup"}
# ts를 6초 미래로 (M8은 거부해야 함)
{"at": 66, "fixture": "equip-status", "set": {"equip_id": "S2-EQ1", "state": "IDLE"}, "ts_shift": 6}
# 7초 동안 1초 재전송을 멈춤 (통신 끊김)
{"at": 102, "mute": "ontrack/v1/equip/Q1-EQ1/status", "for": 7}
```

| 키 | 뜻 |
| --- | --- |
| `at` | 시작 후 몇 초에 보낼지. 위에서 아래로 같거나 커져야 한다 |
| `fixture` | `equip-status`, `line-status`, `vehicle-event-body-registered`, `vehicle-event-step`, `agv-state` |
| `set` | 바꿀 필드. fixture에 있는 필드만 된다(오타 방지). 문자열의 `{yymmdd}`는 오늘 날짜로 바뀐다 |
| `ts_shift` | 그 한 번만 `ts`를 몇 초 옮긴다. `+`는 미래 시각, `-`는 늦게 도착한 이벤트 |
| `label` / `resend` | 같은 `msg_id`·`ts`로 한 번 더 보낸다 (QoS 1 중복) |
| `mute` + `for` | 그 상태 토픽의 1초 재전송을 몇 초 멈춘다 |

- 토픽은 payload의 ID로 만든다(`equip_id` → `ontrack/v1/equip/{equip_id}/status`). 토픽과 내용이 어긋날 수 없다.
- 틀린 줄이 있으면 보내기 전에 줄 번호와 이유를 알려 주고 멈춘다.

## basic 시나리오에 든 상황

| 시각(초) | 상황 | M8에서 확인할 것 |
| --- | --- | --- |
| 3~88 | 차량 1 (CARGO → S2) 정상 | 공정 12단계 완료, 출고 |
| 21~105 | 차량 2 (CHASSIS, 셀 없음) 정상. BF에서 AGV가 늦음 | 공정 11단계, BF 대기 시간 |
| 39~134 | 차량 3 (CARGO → S4) 셀 NG 후 재작업 | 2회차 기록 |
| 64 | 차량 1 S2 END 중복 | 한 번만 반영 |
| 66 | S2-EQ1 상태의 `ts`가 6초 미래 | 거부, 거부 수 증가 |
| 70~82 | S2-EQ2 고장 → 복구 | 고장 이력, 가동률 |
| 76~78 | BF 2칸 모두 참 | 라인 상태 |
| 92 | S4-EQ2 상태의 `ts`가 4초 미래 | 받음 |
| 94 | 차량 2 Q2 START가 END보다 늦게 도착 | 기록 + 순서 이상 표시 |
| 100~104 | M3 정지 (WORKER) | 라인 상태 |
| 101~112 | 검사 라인 대기: 차량 2가 떠나고(100초) 차량 3이 Q1에 오기(115초) 전까지 검사 인버터 `Q-CV1` 정지 | `Q-CV1` STOP → RUN (검사 라인 대기 정지 권고 시연) |
| 102~109 | Q1-EQ1 신호 7초 없음 | 5초 뒤 통신 끊김 → 복구 |
| 108~115 | AGV-P02 신호 7초 없음 | AGV 통신 끊김 → 복구 |
| 134 이후 | 재생 끝, 재전송 멈춤 | 5초 뒤 모두 통신 끊김 (정상) |

ID와 좌표는 기준정보 시트(설비, 스테이션, AGV, 라우팅)를 따른다.

## 정지 권고 장면 (T3-19)

M9 메인 라인 정지 권고(LINE_STOP_RISK)를 보는 장면이다. 공유 fixture 폴더에 둔다. 백엔드 테스트(`LineStopRiskScenarioTest`)도 같은 파일을 재생하기 때문이다.

```bash
python tools/replay/replay.py docs/design/fixtures/line-stop-risk.jsonl   # 약 70초
```

| 시각(초) | 상황 | 되어야 하는 것 |
| --- | --- | --- |
| 10 | BF 2/2, 쉬는 차체 AGV는 S1 북쪽(BF까지 94초)뿐 | WARNING 열림, 여유 24초 |
| 35 | 시간만 흐름 | CRITICAL, 여유 −1초 |
| 40 | AGV-B03이 대기 장소(18초)로 | WARNING으로 내려감, 여유 70초 |
| 45 | BF 1/2 | 여유 189초, 해제 시간 세기 시작 |
| 50~52 | B03 작업 배정 → 취소 | 50초에 여유 108초로 떨어져 해제 시간을 처음부터 다시 셈 |
| 62 | | CLEARED (52초 + 10초) |

- 계산식과 줄마다의 여유 값은 장면 파일 머리말에 있다. 숫자는 `docs/design/master-data` JSON 값이다.
- 실제 앱에서는 판정이 1초마다 돌아 최대 1초 늦을 수 있다.
- 백엔드 재생기(`ScenarioPlayer`)는 정수 초만 지원하고 `resend`·`mute`를 지원하지 않는다. 이 장면에도 쓰지 않는다.

## 통합 시험 장면 (T3-22)

11/16 17:30 팀 통합 시험용이다. AGV는 AGV 시뮬레이터(`simulators/agv`)가, 배차는 FMS(`fms/`)가 맡는다. 이 장면에는 **AGV state가 없다.** 실행 순서 전체는 `docs/plan/integration-1116.md`에 있다.

```bash
python tools/replay/replay.py tools/replay/scenarios/integration.jsonl --hold 300   # 90초 + 300초
```

- `--hold 300`: 장면이 끝난 뒤에도 설비·라인 상태를 계속 보낸다. 없으면 5초 뒤 모두 통신 끊김이 되고, BF 상태를 모르니 정지 권고 계산도 멈춘다. 수동 셀 이벤트를 다 보낼 때까지 켜 둔다.
- 차량 번호·`plan_id`·`plan_seq`는 투입 계획 `PLAN-261116-01`(`docs/design/master-data/production_plan.json`)에 맞췄다. `plan_seq`는 계획의 `seq`(행)이다. FMS는 `plan_id` + `plan_seq`로 task를 찾아 차체 번호를 붙인다.
- 계획 업로드용 CSV: `scenarios/plan-261116-01.csv`(기준정보와 같은지 테스트가 확인). 예비(mosquitto_pub)용 발행 메시지: `scenarios/plan-released-261116-01.json`.

| 차량 | 사양 | 계획 seq | FMS가 고를 셀 | 수동 파일 |
| --- | --- | --- | --- | --- |
| `PV5-261116-0001` | CARGO | 1 | S2 | `manual/0001-S2.jsonl` |
| `PV5-261116-0002` | CHASSIS | 5 | 없음 (BF → Q1) | 없음 |
| `PV5-261116-0003` | CARGO | 1 | **S4** (67초 배차 때 S2는 차량 1이 예약 중) | `manual/0003-S4.jsonl` (FMS가 S2를 고르면 `0003-S2.jsonl`) |

차량 0003의 셀은 FMS `TaskBoard.reservedCells`에서 추정했다. 실제 값은 `ontrack/v1/fms/assignment`의 `cell`을 본다.

### 누가 무엇을 보내나

| 구간 | 보내는 쪽 | 메시지 |
| --- | --- | --- |
| 등록 → M1~M5 → BF 도착 | **재생기** `integration.jsonl` | `BODY_REGISTERED`, `STEP` (M1~M5 `ARRIVE`·`START`·`END`, BF `ARRIVE`) |
| 설비 상태, 라인 상태(IN·M1~M5·BF) | **재생기** `integration.jsonl` | 설비 23대(기준정보 설비 시트 전부), BF 점유(늘리기·줄이기 모두) |
| BF → 셀(1구간), BF → Q1(CHASSIS) | **FMS + AGV 시뮬레이터** | FMS가 BF `ARRIVE`를 보고 order를 보내고, 시뮬레이터가 움직이며 state를 보낸다 |
| 셀 작업 (`ARRIVE`→`START`→`END` OK) | **사람** `manual/*.jsonl --now` | 1구간 task `COMPLETED`를 본 뒤. 셀 `END`(OK)를 받으면 FMS가 2구간을 배차한다 |
| 셀 → Q1(2구간) | **FMS + AGV 시뮬레이터** | |
| 검사(Q1~Q3)·출고 STEP | 없음 | 오늘 범위 밖 |

```bash
# 예: 차량 0001의 1구간 task가 COMPLETED(to_station ST-S2-N)인 것을 본 뒤
python tools/replay/replay.py tools/replay/scenarios/manual/0001-S2.jsonl --now
```

- `--now`는 보내는 순간의 `ts`와 새 `msg_id`를 넣는다(재생기는 원래 그렇게 보낸다). 파일의 `at`대로 0초 ARRIVE, 1초 START, 6초 END를 보낸다.
- **BF 점유는 수동으로 보내지 않는다.** `integration.jsonl` 재생이 BF 상태를 1초마다 다시 보내므로, 손으로 보낸 값은 1초 안에 덮어써진다(토픽마다 발행자는 하나). 그래서 `--now`는 상태 토픽이 든 파일을 거부한다.
- 검사 라인 상태는 라인 상태 토픽에 `Q` 구역이 없어서(계약 §3: IN, M1~M5, BF) **설비 상태**(`Q-CV1`, `Q1-EQ1`~`Q3-EQ1`)로 보낸다.
- 실제 설비 DAS가 일부 설비(예: `S1-PLC1`, `Q-CV1`)를 같이 보내면, 그 설비는 `--exclude-topic ontrack/v1/equip/S1-PLC1/`처럼 빼고 재생한다.

### BF 점유와 정지 권고

| 초 | 상황 | 정지 권고 (쉬는 AGV가 대기 장소에 있을 때) |
| --- | --- | --- |
| 40 | 차량 1 BF 도착, BF 1/2 | 없음. FMS가 1구간 배차 |
| 47 | 차량 2 BF 도착, **BF 2/2**. 차량 3은 M5에 들어옴 | **WARNING**, 여유 ≈ 124 − 18 = 106초, 원인 `BODY_AGV_SHORTAGE` |
| 47~66 | 차량 3이 M5에서 기다림 | WARNING 유지 |
| 65 | BF 1/2 (**추정**: 차량 1을 AGV가 실어 감) | 여유 ≥ 154 → 해제 시간 세기 |
| 66~67 | 차량 3 M5 END → BF 도착 2/2 | 메인 라인에 차가 없음(`NO_RISK`) |
| 72 | BF 1/2 (**추정**: 차량 2를 AGV가 실어 감) | |
| 약 75 | | **CLEARED** |
| 90 | BF 0/2 (**추정**: 차량 3을 AGV가 실어 감) | |

- **WARNING은 AGV와 상관없이 뜬다.** 여유 = (2 − 점유) × 124 + t_next − ETA_AGV이고, BF 2/2이면 t_next ≤ 124라서 여유가 주의 기준(124)보다 항상 작다.
- **CRITICAL은 실제 AGV에 달렸다.** 쉬는 차체 AGV가 대기 장소(BF까지 18초)에 있으면 이 장면에서는 뜨지 않는다(M5 시작 뒤 106초가 지나야 함). 쉬는 차체 AGV가 하나도 없으면 바로 뜬다. 보고 싶으면 시뮬레이터를 `--disable AGV-B03 --disable AGV-B04`로 2대만 켠다. 이때는 90초의 BF 감소가 실제보다 이르다.
- BF 점유를 줄이는 시각은 **추정**이다(배차 + 대기 장소→BF 18초 + 싣기 5초). 시뮬레이터 `--time-scale`, `--dwell-sec`를 바꾸거나 AGV가 늦으면 화면과 어긋난다.
- BF `END`는 보내지 않는다. 셀 `ARRIVE`를 받기 전까지 OnTrack의 현재 공정은 BF로 남는다(차량 0002는 계속 BF).
- 같은 날 다시 재생하면 차체 번호가 겹친다. DB를 비우고, FMS도 다시 시작한다(계획·차량 연결이 메모리에 남음).

## 테스트

브로커 없이 가짜 시계로 돈다. CI에서도 같은 명령을 돌린다.

```bash
python -m unittest discover -s tools/replay -v
```
