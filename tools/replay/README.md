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

## 테스트

브로커 없이 가짜 시계로 돈다. CI에서도 같은 명령을 돌린다.

```bash
python -m unittest discover -s tools/replay -v
```
