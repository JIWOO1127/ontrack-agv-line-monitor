# simulators

실제 공장 설비와 AGV를 대신하는 Python 시뮬레이터다. OnTrack과 FMS를 실물 없이 끝까지 돌려 보려고 만들었다.

```
simulators/
  production/   생산 시뮬레이터: 투입 계획대로 차를 흘리고 설비 상태·사건을 낸다
  agv/          AGV 시뮬레이터: FMS의 VDA 5050 order를 받아 움직이고 state를 낸다
  common/       공통: 기준정보 JSON 읽기(masterdata.py)
```

| 시뮬레이터 | 대신하는 것 | 받는 것 | 내는 것 | 자세히 |
| --- | --- | --- | --- | --- |
| 생산 | 메인 라인·BF·셀·검사 설비 | 투입 계획, FMS 픽업·배송 결과 (MQTT) | 설비·라인 상태와 사건. 기본은 OPC UA(설비 DAS가 MQTT로 바꿈), `--output mqtt`는 직접 발행 | [production/README.md](production/README.md) |
| AGV | 차체 AGV 4대, 부품 AGV 2대 | `uagv/v2/ontrack/{agv_id}/order`, `instantActions` | `state`(1초 + 바뀔 때), `connection`(retained) | [agv/README.md](agv/README.md) |

## 기준정보

- 값(노드·간선·스테이션·AGV 등)은 코드에 넣지 않고 `common/masterdata.py`가 기준정보 JSON에서 읽는다.
- 실행(CLI) 기본 지도는 단방향 순환로 `docs/design/master-data-loop/`다(T3-115, [ADR-0023](../docs/adr/0023-one-way-loop-traffic.md)).
- 시험은 `docs/design/master-data/`를 읽는다.
- 기준정보 원본은 저장소 JSON이다. 고치는 법은 [tools/master-data](../tools/master-data/README.md).

## 실행

Python 3.11. 브로커(`docker compose up -d`)가 먼저 떠 있어야 한다. 명령은 이 폴더에서 실행한다.

```bash
cd simulators
python -m production --dry-run --spec CARGO --qty 2          # 브로커 없이 흐름만 출력
python -m production --output opcua --host localhost --port 1883
python -m agv --host localhost --port 1883
```

띄우는 순서(DB·브로커 → 백엔드 → 화면 → 계획 발행 → FMS → AGV → 생산)와 옵션은 각 README와 [docs/GUIDE.md](../docs/GUIDE.md)를 본다.

## 시험

```bash
cd simulators
python -m unittest discover -s . -v      # 저장소 루트에서는 -s simulators
```

MQTT 통합 시험은 로컬 Mosquitto가 있어야 하고, 없으면 건너뛴다.

## 알아 둘 것

- AGV 시뮬레이터는 `safetyState.fieldViolation`을 항상 `false`로 보낸다. 장애물로 서는 상황은 재현하지 않는다.
- 생산 상태 저장·복원은 명시적으로 켜야 한다([docs/guides/production-checkpoint.md](../docs/guides/production-checkpoint.md)). AGV 운송 중 자동 재개는 하지 않는다.
