# 공유 fixture

인터페이스 계약(`docs/design/interface.md`)의 예시 메시지를 파일로 둔 것이다. 보내는 쪽과 받는 쪽이 같은 파일로 테스트한다.

| 파일 | 토픽 | 계약 절 |
| --- | --- | --- |
| `equip-status.json` | `ontrack/v1/equip/{equip_id}/status` | 3.1 |
| `equip-data.json` | `ontrack/v1/equip/{equip_id}/data` | 3.2 (T3-47) |
| `equip-event-judgment.json`, `equip-event-fault.json`, `equip-event-recover.json`, `equip-event-kit-consumed.json`, `equip-event-kit-supplied.json` | `ontrack/v1/equip/{equip_id}/event` (`event_type` 5종) | 3.3 (T3-47) |
| `line-status.json` | `ontrack/v1/line/{zone_id}/status` | 3.4 |
| `vehicle-event-body-registered.json` | `ontrack/v1/vehicle/event` | 3.5 |
| `vehicle-event-step.json` | `ontrack/v1/vehicle/event` | 3.5 |
| `agv-state.json` | `uagv/v2/ontrack/{agv_id}/state` | 3.9 (VDA 5050 2.1.0) |
| `fms-task.json`, `fms-task-kit-supply.json` | `ontrack/v1/fms/task` | 3.7 (T3-26, T3-71) |
| `fms-assignment.json` | `ontrack/v1/fms/assignment` | 3.8 (T3-26) |
| `plan/plan-it-ok.csv`, `plan/plan-it-invalid.csv` | `POST /api/plans` 입력 (T3-11 통합 시험) | 4 |
| `plan/plan-released-it.example.json` | `ontrack/v1/plan/released` (정상 CSV를 발행한 실제 메시지) | 3.6 |

### 장면 (재생기 시나리오)

| 파일 | 내용 |
| --- | --- |
| `line-stop-risk.jsonl` | 정지 권고 WARNING → CRITICAL → CLEARED (T3-19). 시각별 기대값은 파일 머리말과 `tools/replay/README.md` |

재생기(`tools/replay/`)와 백엔드 테스트(`LineStopRiskScenarioTest`)가 같은 파일을 재생한다.

## 누가 쓰나
- 재생기(`tools/replay/`): 이 파일을 바탕으로 값을 바꿔 MQTT로 보낸다.
- 수집·실적(M8) 계약 테스트: 파일마다 모든 필드가 빠짐없이 읽히는지 확인한다(T3-8 2단계).
- 설비 DAS, FMS, AGV 시뮬레이터: 자기가 만든 메시지와 필드 이름·형식을 비교할 때 쓴다.

## 규칙
- 형식을 바꾸려면 **인터페이스 계약을 먼저 고치고** 이 파일을 같은 PR에서 고친다.
- ID와 코드 값은 기준정보 시트 값을 쓴다: 설비(`S2-EQ1`), 구역(`BF`), 사양(`CARGO`), 노드(`D_S2`), AGV(`AGV-B01`).
- `msg_id`와 `ts`는 예시 값이다. 재생기는 보낼 때마다 새 `msg_id`와 지금 시각으로 바꾼다.
- 시각은 `+09:00`을 붙인 ISO 8601이다. AGV `state`만 예외다(아래).

## AGV state (VDA 5050)
- VDA 5050 2.1.0 `state` 스키마의 필수 필드를 모두 넣었다. 스키마: VDA5050 GitHub 저장소 `2.1.0` 태그의 `json_schemas/state.schema`
- VDA 5050 형식이라 `msg_id`·`ts`가 없다. 대신 `headerId`(토픽마다 1씩 증가)와 `timestamp`(UTC, `Z`)가 있다. 받는 쪽은 `serialNumber` + `headerId` + `timestamp`로 중복을 막는다(T3-8 decision D-029).
- OnTrack이 쓰는 필드는 계약 3.9에 적힌 것뿐이다: `agvPosition`, `lastNodeId`, `driving`, `batteryState.batteryCharge`, `errors`, `loads`, `orderId`, `nodeStates`, `edgeStates`. 작업 중 판단은 `nodeStates`·`edgeStates`·`driving`·`loads`로 한다(`orderId`는 주문을 끝내도 남는다).
- `loads[].loadType`은 차체 `BODY`, 키트 `KIT`로 쓴다. `mapId`는 `plant-east` 하나다.
