# 설비 DAS 노드 주소표 (OPC UA·MC 3E·Modbus → MQTT)

- 상태: **합의용 초안 v2.2** (2026-11-18, main 정본 simulator-output.md에 맞춤, T3-41). `TBD`와 §9 결정 항목을 정하면 "확정"으로 바꾼다.
  - v2.2: Browse 경로(슬래시)와 실제 NodeId(점 표기, OnTrackFactory 접두사 없음)를 구분하고, `Factory.OutCount`·`Factory.SimTime`을 MQTT 미발행 선택 점검 값으로 적음(§3, §4.5, §6.1).
  - v2.1 (11/17): v1에 최승재 리뷰(11/17 11:18), 강사님 공식 접속 정보(11/17) 반영.
- 합의할 사람: 서지우(설비 DAS, Node-RED), 최승재(생산 시뮬레이터 OPC UA, T3-28), 정예림(FMS가 받는 필드)
- 기준: `docs/design/interface.md` §2·§3(메시지 형식), `docs/design/simulator-output.md`(생산 OPC UA 출력 정본), 기준정보 설비·태그 시트, `docs/plan/T3-28.md` §3·§4(계약표 열과 사건 전달 요구)
- 이 문서가 정하는 것: **DAS가 어디서 무엇을 읽어 어떤 토픽·필드로 바꾸는가.** 메시지 모양은 interface.md가 기준이고 여기서 바꾸지 않는다.
- 기준정보 태그 시트의 OPC UA 주소는 지금 `OnTrackFactory/...` 형식이다. 이것은 **Browse 경로**이고 실제 NodeId(§3, `Equip.S2-EQ1.Snapshot`처럼 접두사 없는 점 표기)와 다르다. 시트를 NodeId 기준으로 고칠지는 이 문서 확정 후 정한다(시트 수정은 승인 후).

## 1. 전체 구조

```
생산 시뮬레이터 (OPC UA 서버) ── OPC UA ──┐
S1-PLC1 (실물 PLC)            ── MC 3E ───┼─▶ 설비 DAS (Node-RED) ─▶ MQTT 브로커 ─▶ OnTrack, FMS, 생산 시뮬레이터(§7)
Q-CV1 (실물 인버터)           ── Modbus TCP┘
AGV 시뮬레이터 ─────────────── MQTT(VDA 5050, 브로커에 직접) ──────────▶ (DAS를 거치지 않음)
```

- 생산 시뮬레이터는 MQTT로 설비 값을 내지 않는다(`--output opcua`). 입력(`plan/released`, `fms/task`, §7의 실물 상태)은 MQTT로 받는다.
- 한 토픽의 발행자는 하나다(interface.md §2). 같은 `equip_id`를 시뮬레이터와 실물이 동시에 내지 않는다.
- OPC UA 서버는 하나이고, 그 안에서 설비·구역별로 노드를 나눈다.

## 2. 누가 어떤 설비를 내는가 (설비 23개)

| 원천 | 설비 | 개수 | DAS 입력 | DAS 출력 |
| --- | --- | --- | --- | --- |
| 생산 시뮬레이터 | IN-EQ1, M1-EQ1, M2-EQ1, M3-EQ1, M3-EQ2, M4-EQ1, M5-EQ1, BF-EQ1 | 8 | OPC UA | status 그대로 (D1) |
| 생산 시뮬레이터 | S2-EQ1, S2-EQ2, S3-EQ1, S3-EQ2, S4-EQ1, S4-EQ2 | 6 | OPC UA | status 그대로 |
| 생산 시뮬레이터 | Q1-EQ1, Q2-EQ1, Q3-EQ1 | 3 | OPC UA | status 그대로 |
| 생산 시뮬레이터 + 실물 PLC | S1-EQ1, S1-EQ2 | 2 | OPC UA + MC 3E | **필드별로 합쳐서** 낸다 (§4.2, D2) |
| 실물 | S1-PLC1 | 1 | MC 3E (192.168.0.50, 3조 포트 8003, Q03UDV) | status, data |
| 실물 | Q-CV1 | 1 | Modbus TCP (192.168.0.100:502) | status, data |
| AGV state | CHA-EQ1, CHB-EQ1 (충전기) | 2 | 없음. 충전 여부는 AGV state로 안다(설비 시트 `das` 비어 있음) | 없음 |

충전기는 기준정보의 `equip_type=충전기`로 식별해 설비 통신 끊김 감시에서 제외한다(T3-19 후속).
설비 API·WebSocket은 `comm_monitored=false`와 현재 상태 `null`을 보내며 과거 이력은 유지한다.
재시작·기준정보 재적용 시 남아 있던 충전기 COMM_LOST 경보는 서비스 경로로 해제한다.
화면은 충전기를 설비 통신 끊김 집계에서 제외하고, 충전 여부는 기존 AGV state를 사용한다.
일반 설비와 AGV의 통신 감시 기준은 유지한다.

- OPC UA로 상태를 받는 설비: **19개** (8 + 6 + 3 + 2). 그중 17개는 그대로, S1-EQ1·S1-EQ2는 PLC와 합쳐서 낸다.
- 조립 셀은 셀 전체 사이클 타임 하나로 계산하고, EQ1·EQ2는 각각 status를 낸다(T3-28).
- 라인(구역) 상태는 **7개**: `IN`, `M1`~`M5`, `BF` (`line/{zone_id}/status`).

## 3. OPC UA 서버 공통

| 항목 | 값 |
| --- | --- |
| endpoint | `opc.tcp://127.0.0.1:4840/ontrack/` (시뮬레이터와 DAS가 같은 PC, simulator-output.md §2). LAN·Docker 접근 주소는 TBD(공동 확인). 기준정보 endpoint `192.168.0.40:4840`도 확정 전 |
| namespace URI | `urn:ontrack:production-sim` |
| ns 번호 | DAS는 숫자를 고정하지 않고 namespace URI로 index를 찾는다. `ns=2`는 현재 시험의 예시이며 **고정 계약이 아니다** |
| 보안 | None / Anonymous, 클라이언트 쓰기 불가. 외부망에 열지 않는다 |
| NodeId | **문자열 NodeId** `ns=<idx>;s=<Browse 경로를 .으로 이은 것>`. 재시작해도 같은 ID. 아래 "주소 표기" 참고 |
| 서버 heartbeat | NodeId `ns=<idx>;s=Server.Heartbeat` UInt32, 실제 1초마다 +1, 상한에서 순환 (§6.1) |
| 시각 | 노드 값의 SourceTimestamp = 생산 코어의 사건 시각. MQTT `ts`는 이 값을 KST(+09:00)로 바꿔 쓴다 |

### 3.1 주소 표기: Browse 경로와 NodeId

| 구분 | S2-EQ1 예 |
| --- | --- |
| 화면 탐색 경로(Browse) | `Objects → OnTrackFactory → Equip → S2-EQ1 → Snapshot` |
| 실제 변수 NodeId (정본) | `ns=<idx>;s=Equip.S2-EQ1.Snapshot` |
| namespace index=2일 때 | `ns=2;s=Equip.S2-EQ1.Snapshot` |
| Node-RED Inject topic 예 | `ns=2;s=Equip.S2-EQ1.Snapshot;datatype=String` |

- `OnTrackFactory`는 Browse 루트다. **NodeId 문자열에는 `OnTrackFactory` 접두사를 넣지 않는다.**
- 이 문서의 `Equip/{id}/Snapshot`, `Line/{zone}/Snapshot` 같은 슬래시 표기는 OnTrackFactory 아래 **상대 Browse 경로**다. DAS 설정에는 점으로 이은 NodeId(`Equip.{id}.Snapshot`, `Line.{zone}.Snapshot`)를 쓴다.
- `;datatype=String`은 Node-RED OPC UA 노드의 입력 힌트이며 NodeId의 일부가 아니다.

## 4. 상태 (현재 값)

### 4.1 스냅숏 노드: 한 번에 읽고, 어느 필드가 바뀌어도 감지한다

v1은 `State`가 바뀔 때만 다른 필드를 읽었다. 그러면 차체 번호나 BF 점유만 바뀐 경우를 놓치고, 여러 노드를 따로 읽는 사이에 값이 섞일 수 있다(리뷰 2번). 그래서 설비·구역마다 **스냅숏 노드 하나**를 둔다.

| Browse 경로 (OnTrackFactory 아래) | 실제 NodeId | 타입 | 뜻 |
| --- | --- | --- | --- |
| `Equip/{id}/Snapshot` | `ns=<idx>;s=Equip.{id}.Snapshot` | String (JSON) | 그 설비 status의 모든 필드 + `rev` |
| `Line/{zone}/Snapshot` | `ns=<idx>;s=Line.{zone}.Snapshot` | String (JSON) | 그 구역 line status의 모든 필드 + `rev` |

```json
ns=<idx>;s=Equip.S2-EQ1.Snapshot = {"rev":57,"t":"2026-11-17T14:03:21.500+09:00","state":"RUN","current_body_no":"PV5-261117-0003","alarm_code":null}
ns=<idx>;s=Line.BF.Snapshot      = {"rev":12,"t":"2026-11-17T14:03:20.000+09:00","state":"RUN","occupied":1,"capacity":2,"stop_reason":null}
```

규칙:

- `rev`(갱신 순번)는 그 설비·구역의 필드가 **하나라도** 바뀌면 +1. 서버는 JSON 전체를 한 번에 쓴다. 노드 하나라서 DAS가 읽는 값이 섞이지 않는다.
- DAS는 `Snapshot`을 구독한다. 값이 바뀌면(= `rev`가 바뀌면) 즉시 MQTT로 보내고, 바뀌지 않아도 1초마다 마지막 값을 다시 보낸다(interface.md §2 "바뀔 때 + 1초", retained).
- 사람이 브라우저로 보기 쉽게 `State`, `CurrentBody` 같은 필드별 노드를 같이 둘 수 있다. **DAS는 `Snapshot`만 읽는다.**
- 초깃값: 서버 시작 직후 모든 설비 `{"rev":1,"state":"IDLE",...}`, 구역 `{"rev":1,"state":"RUN",...}`, BF `capacity`는 기준정보 값.

### 4.2 설비 status → `ontrack/v1/equip/{equip_id}/status` (interface.md §3.1)

| MQTT 필드 | 17개 설비 | S1-EQ1·S1-EQ2 (D2: 필드별 합치기) |
| --- | --- | --- |
| `state` | Snapshot `state` | **S1-PLC1의 `state`** |
| `alarm_code` | Snapshot `alarm_code` | **S1-PLC1의 `alarm_code`** |
| `current_body_no` | Snapshot `current_body_no` | **시뮬레이터 Snapshot `current_body_no`** |
| `source` | `"OPC_UA"` | `"MC_3E"` (상태 원천이 PLC) |
| `ts` | Snapshot `t` | PLC와 시뮬레이터 중 늦은 시각 |

S1 합치기 규칙:

- 셀 운전 여부는 PLC 하나로 판단한다(설비 시트 S1-PLC1 행). 차체 번호·판정·키트는 시뮬레이터가 안다.
- PLC 값이나 시뮬레이터 Snapshot 중 하나가 바뀌면 다시 합쳐서 보낸다. 1초마다 재전송도 한다.
- **PLC가 끊기면(§6.1) S1-EQ1·S1-EQ2 status도 보내지 않는다.** 운전 상태를 모르기 때문이다. OnTrack이 COMM_LOST로 표시한다.
- 시뮬레이터 Snapshot의 S1 `state`는 실물 모드에서 DAS가 쓰지 않는다(시뮬레이터 혼자 시험할 때만 의미 있음).
- 판정·키트 사건(§5)은 S1도 시뮬레이터 사건을 그대로 보낸다.

### 4.3 라인 status → `ontrack/v1/line/{zone_id}/status` (interface.md §3.4)

구역 7개. Snapshot의 `state`, `stop_reason`을 그대로 보내고, BF만 `occupied`, `capacity`를 더한다. 태그 시트의 `MainLine/State` 한 개(메인 라인 전체 상태)는 구역별 7개로 바꾼다. 계약이 구역별이기 때문.

### 4.4 키트 재고

| Browse 경로 | 실제 NodeId | 타입 | 용도 |
| --- | --- | --- | --- |
| `Cells/{cell}/Kits/{kit_code}/Stock` | `ns=<idx>;s=Cells.{cell}.Kits.{kit_code}.Stock` | Int32 | DAS가 재접속 직후 현재 재고를 확인. 재고가 바뀌는 순간은 §5의 `KIT_CONSUMED`·`KIT_SUPPLIED` 사건으로 보낸다 |

셀·키트 조합: S1–KIT-S1, S2–KIT-S2, S3–KIT-S3, S4–KIT-S1·KIT-S2·KIT-S3 (기준정보 키트 시트).

### 4.5 선택 점검 값: MQTT 발행 없음

| Browse 경로 | 실제 NodeId | 타입 | 뜻 | DAS 처리 |
| --- | --- | --- | --- | --- |
| `Factory/OutCount` | `ns=<idx>;s=Factory.OutCount` | UInt64 | 이번 가상 실행의 OUT 출고 수 | **선택 점검용. MQTT 발행 없음. DAS 필수 수집 대상 아님** |
| `Factory/SimTime` | `ns=<idx>;s=Factory.SimTime` | Double | 시작 후 가상 경과 초 | **선택 점검용. MQTT 발행 없음. DAS 필수 수집 대상 아님** |

- `OutCount`는 셀 조립 실적이나 실물 PLC 생산 수가 아니고, 서버를 다시 켜면 새 실행으로 초기화된다. 출고는 기존 `vehicle/event`의 OUT `END` 사건(§5.4 공정 진행)으로 이미 전달하므로 **같은 완료를 따로 중복 발행하지 않는다.**
- `SimTime`은 실제 수집 시각도 heartbeat도 아니다. 배속이면 실제 시간과 다르다. MQTT `ts`는 Snapshot·사건의 `t`로 만들고, 끊김은 `Server.Heartbeat`로 판정한다(§6.1).
- 노드가 있다고 MQTT 메시지 계약이 생기는 것은 아니다. 새 토픽·필드를 만들지 않는다(근거: simulator-output.md §7, `simulators/production/README.md`).

## 5. 사건 (한 번 일어난 일. 놓치면 안 됨)

### 5.1 왜 상태 노드로는 안 되나

사건은 값이 같아도 새로 일어나고(연속 NG, 같은 차의 ARRIVE→START), 한 tick에 여러 개가 생긴다. 값 하나로 표현하면 놓친다. 그래서 **순번이 붙은 사건 버퍼**로 전달한다. 태그 시트의 `NewBody`, `CurrentBody`, `Judgment`·`NgCode` 노드는 이 방식으로 대체한다.

### 5.2 사건 버퍼

| Browse 경로 | 실제 NodeId | 타입 | 뜻 |
| --- | --- | --- | --- |
| `Events/RunId` | `ns=<idx>;s=Events.RunId` | String | 시뮬레이터를 켤 때마다 새로 만드는 ID(UUID) |
| `Events/LastSeq` | `ns=<idx>;s=Events.LastSeq` | UInt32 | 마지막 사건 순번. 사건이 생길 때마다 +1. 1부터 |
| `Events/Buffer` | `ns=<idx>;s=Events.Buffer` | String[] (최근 N개, N = 256 제안) | 사건 한 개 = JSON 문자열 한 칸. 오래된 것부터 순서대로 |

- 서버는 `Buffer`를 먼저 쓰고 `LastSeq`를 나중에 쓴다. DAS가 `LastSeq` 변화를 보고 `Buffer`를 읽을 때 새 사건이 이미 들어 있게 하기 위해서다.
- 사건 한 칸의 JSON. `body`의 필드 이름은 interface.md 메시지와 같다.

```json
{"seq":1042,"t":"2026-11-17T14:03:21.500+09:00","topic":"vehicle/event",
 "body":{"event_type":"STEP","body_no":"PV5-261117-0003","step_id":"S2","phase":"END","result":"NG","ng_code":"NG01"}}
```

### 5.3 DAS 처리 규칙 (v2: 재접속하면 이어서 보낸다)

DAS는 `RunId`와 `보낸 마지막 seq`를 **Node-RED 파일 컨텍스트**에 저장한다(Node-RED를 다시 켜도 남도록. `settings.js`의 `contextStorage`에 파일 저장소 설정 필요).

| 상황 | 처리 |
| --- | --- |
| 평소 | `LastSeq`가 바뀌면 `Buffer`에서 `seq > 보낸 마지막 seq`인 칸을 순서대로 보낸다 |
| **같은 RunId로 재접속** (네트워크 끊김, Node-RED 재시작) | 저장한 마지막 seq **다음부터** 이어서 보낸다. v1의 "버퍼 전부 건너뛰기"는 차량 등록·셀 완료가 빠져 FMS 흐름이 멈추므로 버린다(리뷰 1번) |
| RunId가 바뀜 (시뮬레이터 재시작) | 마지막 seq를 0으로 두고 새 버퍼를 처음부터 보낸다 |
| 저장된 값이 없음 (DAS 첫 실행) | 지금 버퍼를 처음부터 보낸다. 이미 받은 사건이면 받는 쪽이 msg_id로 버린다 |
| 버퍼의 가장 오래된 seq > 마지막 seq + 1 | 그 사이 사건을 **놓친 것**. 로그에 남기고 이어서 보낸다(복구하지 않음). N은 끊김을 견딜 시간을 보고 정한다 |

- **msg_id는 `RunId`와 `seq`로 만든다**(UUIDv5(`RunId`, `seq`)). 같은 사건을 다시 보내도 msg_id가 같아서 OnTrack·FMS가 중복을 버린다. 이 규칙 덕분에 "애매하면 다시 보낸다"가 안전하다.
- MQTT 토픽은 `ontrack/v1/` + `topic`, 본문은 `body` + `msg_id` + `ts`(= `t`).
- 사건 버퍼 순서 = 코어가 만든 순서. DAS는 순서를 바꾸지 않는다.
- `vehicle/event`, `equip/event`는 retained를 쓰지 않는다(interface.md §1).
- 문자열 배열 읽기가 Node-RED OPC UA 노드에서 되는지 **연결 시험 후 확정한다**(§10). 안 되면 대안: OPC UA Events, 또는 `Events/Slot/000`~`255` 문자열 노드 256개.

### 5.4 사건 종류와 MQTT 변환

| 사건 | 코어 원천 | `topic` | `body` (interface.md) |
| --- | --- | --- | --- |
| 차체 등록 | `BodyRegistered` | `vehicle/event` | §3.5 `event_type: BODY_REGISTERED`, `body_no`, `spec`, `plan_id`, `plan_seq` |
| 공정 진행 | `Step` | `vehicle/event` | §3.5 `event_type: STEP`, `body_no`, `step_id`, `phase`, `result`, `ng_code` |
| 판정 | `EquipEvent` JUDGMENT | `equip/{id}/event` | §3.3 `body_no`, `result`, `ng_code` |
| 고장 | `EquipEvent` FAULT | `equip/{id}/event` | §3.3 `alarm_code` |
| 복구 | `EquipEvent` RECOVER | `equip/{id}/event` | §3.3 `alarm_code: null` |
| 키트 사용 | `EquipEvent` KIT_CONSUMED | `equip/{id}/event` | §3.3 `body_no`, `kit_code`, `stock` |
| 키트 보충 | `EquipEvent` KIT_SUPPLIED | `equip/{id}/event` | §3.3 `kit_code`, `qty`, `stock` |

키트 필드는 PR #33(interface.md §3.3 표)을 따른다.

## 6. 끊김 감지

### 6.1 DAS의 판정 기준 (v2: 2초)

v1은 heartbeat가 5초 동안 안 바뀌면 끊김으로 봤다. 그러면 DAS 5초 + OnTrack 5초로 화면 표시가 최대 약 10초 늦다(리뷰 추가 2번). 그래서 DAS 기준을 줄인다.

| 원천 | 끊김 판정 (제안) | 그때 DAS가 하는 일 |
| --- | --- | --- |
| 시뮬레이터 | 접속 끊김, 또는 `Server.Heartbeat`(NodeId `ns=<idx>;s=Server.Heartbeat`, 1초 +1)가 **2초** 동안 안 바뀜 | 시뮬레이터 설비 status·**line status** 재전송 중단. S1-EQ1·EQ2도 중단 |
| S1-PLC1 | 읽기 실패, 또는 D200(매초 무작위로 바뀜)이 **3회(3초) 연속** 같음 | S1-PLC1, S1-EQ1, S1-EQ2 status 재전송 중단 |
| Q-CV1 | Modbus 읽기 실패 (인버터는 heartbeat 없음) | Q-CV1 status 재전송 중단 |

- 시뮬레이터 끊김은 `Server.Heartbeat`로만 판정한다. `Factory.SimTime`(가상 시간, 배속이면 실제와 다름)이나 Snapshot `t`(값이 바뀔 때만 갱신)로 판정하지 않는다(§4.5, simulator-output.md §4·§7).
- DAS는 `COMM_LOST`를 따로 보내지 않는다(계약에 없는 값). 재전송을 멈추면 OnTrack이 한 번 받은 설비의 status가 5초 동안 안 오면 `COMM_LOST`로 본다(interface.md §2, `EquipmentTracker.checkCommLost`). 라인도 같다(`LineCondition.COMM_LOST`).
- 예상 지연: 실제 끊김 → DAS 2초 → 마지막 전송 후 OnTrack 5초. 마지막 전송이 끊김 직전이므로 **약 5~7초 안**에 화면에 뜬다(예상값. §10 시험 4에서 측정해 적는다).
- 더 줄이려면 OnTrack의 판정 시간(기준정보 운영 기준 시트)을 바꿔야 하고, 그러면 AGV 판정도 같이 바뀐다. 시험 결과를 보고 정한다(D7).

### 6.2 복구

끊김이 풀리면 DAS는 바로 status 재전송을 다시 시작한다. 시뮬레이터 사건은 §5.3 규칙대로 이어서 보낸다.

## 7. 실물 상태가 생산 시뮬레이터에 주는 영향 (D3·D4)

생산 시뮬레이터는 DAS가 낸 실물 status를 **MQTT로 구독**해서 가상 라인에 반영한다. 구독 토픽: `ontrack/v1/equip/S1-PLC1/status`, `ontrack/v1/equip/Q-CV1/status` (retained라 켜자마자 마지막 값을 받는다).

| 실물 상태 | S1 셀 (S1-PLC1) | 검사 라인 Q1~Q3 (Q-CV1) |
| --- | --- | --- |
| `RUN` | 정상 진행 | 정상 진행 |
| `IDLE` | 정상 진행 (대기일 뿐) | — |
| `STOP` | 셀 작업 시간 멈춤. 들어온 차는 셀에서 기다림 | Q1~Q3 진행 멈춤. 차는 그 자리에서 기다림 |
| `FAULT` | STOP과 같음 + 시뮬레이터는 S1 판정을 내지 않음 | STOP과 같음 |
| status가 5초 동안 안 옴 (끊김) | **멈춤** (상태를 모르면 멈춘 것으로 본다) | **멈춤** |
| 받은 적 없음 (시작 직후) | 정상 진행 (실물 없이 시뮬레이터만 돌릴 때) | 정상 진행 |
| 복구 (`RUN`으로 돌아옴) | 남은 작업 시간부터 이어서 | 이어서 |

- FMS는 S1-EQ1·EQ2 status(§4.2에서 PLC 상태로 합쳐짐)가 FAULT면 다음 차를 S4로 보낸다(배정 시점 판단, FMS README). 그래서 "실물 PLC 고장 → 가상 S1 멈춤 → 새 차는 S4로"가 된다.
- 이미 S1에 들어가 있던 차는 복구될 때까지 기다린다. 재배정은 T3-27 범위다.
- Q1~Q3는 line status 대상이 아니므로(구역 7개만) 검사 라인 멈춤은 설비 status와 차량 STEP 지연으로 드러난다.

## 8. 실물 설비

출처: **강사님 제공 접속 정보(11/17)**. 공식 자료에 없는 값은 "미확인"으로 표시한다.

### 8.1 S1-PLC1 (MC 3E) → `equip/S1-PLC1/status`, `equip/S1-PLC1/data`

| 항목 | 값 (공식) |
| --- | --- |
| CPU | Q 시리즈 Q03UDV |
| 접속 | 192.168.0.50, 와이파이 `smartfactory`에 붙어야 함 |
| 포트 | 조별 고정. 1조 8001, 2조 8002, **3조 8003**, 4조 8004, 5조 8005 (강사 8000) |
| 제약 | **포트 하나에 접속 하나.** 다른 PC가 8003에 붙어 있으면 접속 불가 |
| 자동 값 | D200, D202, D204: 강사님 래더가 매초 무작위 값으로 바꿈(읽기 전용으로 취급) |
| 쓸 수 있는 영역 | 그 외 D200~D9000. 읽고 쓰기로 응용 가능. 조별 구획은 공식으로 정해지지 않음 |

**포트 제약의 영향(확인 필요, D9):** 3조가 쓸 수 있는 포트는 8003 하나다. 작업자 HMI(산업용 수집 도구)와 설비 DAS(Node-RED)가 **동시에** PLC에 붙으면 한쪽은 접속되지 않을 수 있다. 강사님께 확인할 것: 같은 PC의 두 프로그램이 8003을 같이 쓸 수 있는지, 안 되면 PLC는 둘 중 누가 읽을지.

**3조 레지스터 구획 (제안):** 다른 조와 겹치지 않게 조 번호로 나눈다. 3조는 **D3000~D3099**. 다른 조에도 같은 규칙(1조 D1000~, 2조 D2000~ …)을 제안한다. 래더를 고치지 않고, HMI·DAS가 MC 프로토콜로 읽고 쓴다.

| 의미 | 주소 (제안) | 쓰는 쪽 | 타입 | MQTT |
| --- | --- | --- | --- | --- |
| 생존 확인 | **D200** (강사님 자동 값) | PLC 래더 | WORD, 매초 바뀜 | 바뀌지 않으면 끊김(§6.1). data `values.d200` |
| 셀 상태 | D3000 | 작업자 HMI(운전·정지·고장 버튼) | WORD (0 STOP, 1 IDLE, 2 RUN, 3 FAULT) | status `state` |
| 알람 코드 | D3001 | 작업자 HMI | WORD (0 = 없음) | status `alarm_code` (0이면 `null`) |
| 누적 생산 수 | D3002 | (정할 것) | WORD | data `values.count` |

- `source`: `"MC_3E"`. 주기 1초. 한 번에 읽는다: `D200` 1개 + `D3000` 3개(두 번 읽기) 또는 노드가 허용하면 각각.
- D200은 무작위 값이라 우연히 같은 값이 연속될 수 있다. **3회(3초) 연속 같을 때** 끊김으로 본다.
- v1 제안(D300~D307 + 래더 heartbeat)은 공식 자료에 맞춰 버린다. 기준정보 태그 시트 S1-PLC1 행(M110·M111·D100)과 기준정보의 CPU 표기(Q03UDE)는 승인 후 고친다.

### 8.2 Q-CV1 (Modbus TCP) → `equip/Q-CV1/status`, `equip/Q-CV1/data`

| 항목 | 값 (공식) |
| --- | --- |
| 접속 | 192.168.0.100:502 (TCP). 인버터의 Modbus RTU(시리얼)를 미니 서버 PC가 TCP로 바꿔 줌 |
| 주소 표기 | `0x0005` = `40005`. Node-RED Modbus 노드의 Address는 0부터 세므로 **`40005` → Address 4** |

| 의미 | 주소 | 공식 | 스케일 | MQTT |
| --- | --- | --- | --- | --- |
| 설정 주파수 | 0x0005 (40005) | 예 | 0.01 Hz | data `values.set_hz` |
| 운전 지령 | 0x0006 (40006) | 예 | 비트 의미 미확인 | data `values.run_cmd` (원값) |
| 현재 주파수 | 0x000A (40010) | 예 | 0.01 Hz | data `values.output_hz`, status `state` 판단 |
| (계산) 운전 중 | 현재 주파수 > 0 | — | true/false | data `values.run` (status `state`가 `RUN`인지와 같음) |
| 출력 전류 | 0x0009 | 미확인 (태그 시트) | 0.1 A | data `values.output_a` |
| 운전 상태 / 트립 | 0x000E / 0x000F | 미확인 (태그 시트) | 비트 | 확인 전에는 쓰지 않음 |

- 읽기: **Address 4, Quantity 6** (0x0005~0x000A). 배열 [0] 설정 주파수, [1] 운전 지령, [4] 출력 전류, [5] 현재 주파수.
- status `state`: 현재 주파수 > 0 이면 `RUN`, 0이면 `STOP` (공식 값만으로 판단). `FAULT`는 트립 레지스터를 확인한 뒤 더한다.
- `source`: `"MODBUS_TCP"`. 주기 1초.
- 운전 지령·설정 주파수 쓰기는 작업자 HMI가 기본이고, DAS의 MQTT 경로와 관계없다. 처음 쓰기 전 강사님 안전 확인.
- 확인한 값(11/17 Node-RED debug): Address 4에서 읽은 첫 값 4000 = 설정 주파수 40.00 Hz. 공식 표기와 맞다.

## 9. 정할 것

| # | 질문 | 상태 |
| --- | --- | --- |
| D1 | 메인 라인 설비 8개의 `equip/status`를 낼까 | **합의(11/17): 낸다.** interface.md §2 "메인 라인은 라인 상태와 STEP만" 문구를 고친다 |
| D2 | S1-EQ1·EQ2 status는 누가 내나 | **제안: §4.2 필드별 합치기.** state·alarm_code는 PLC, current_body_no는 시뮬레이터. PLC가 끊기면 안 냄 |
| D3 | 실물 PLC 상태가 가상 S1 셀에 주는 영향 | **제안: §7 표.** 최승재가 생산 시뮬레이터에 입력 처리 추가 |
| D4 | Q-CV1 상태가 가상 검사 라인에 주는 영향 | **제안: §7 표** |
| D5 | 사건 전달 방식 | 사건 버퍼(§5.2) 기본. 문자열 배열 연결 시험 후 확정 |
| D6 | `KIT_SUPPLIED`와 키트 필드 | PR #33 머지로 확정 |
| D7 | 끊김 표시 목표 시간 | **제안: DAS 2초 판정, 목표 7초 이내.** 시험 4 측정값을 보고 확정 |
| D8 | 상태 읽기 방식 | **제안: §4.1 스냅숏 노드 + rev** (리뷰 2번) |
| D9 | PLC 포트 8003을 HMI와 DAS가 같이 쓸 수 있나 | **강사님 확인 필요** (§8.1). 안 되면 PLC 읽는 쪽을 하나로 정함 |
| D10 | 3조 레지스터 구획 | **제안: D3000~D3099** (조 번호 규칙). 다른 조와 합의 |

## 10. 연결 시험 (확정 전에 먼저)

1. 설비 하나(NodeId `ns=<idx>;s=Equip.S2-EQ1.Snapshot`)를 OPC UA → DAS → MQTT까지 보내 OnTrack 설비 카드에 뜨는지 본다. `current_body_no`만 바꿔도 MQTT가 즉시 나가는지 본다.
2. 사건 버퍼로 한 tick에 ARRIVE→START 두 개, 연속 NG 두 개를 보내 순서·개수가 그대로 MQTT에 나오는지 본다(문자열 배열 읽기 확인 포함).
3. DAS(Node-RED)를 껐다 켜서 **꺼져 있던 동안의 사건이 이어서 나오는지**, 이미 보낸 사건은 msg_id가 같아 OnTrack에 두 번 쌓이지 않는지 본다. 시뮬레이터를 껐다 켜서 `RunId`가 바뀌면 처음부터 세는지 본다.
4. 시뮬레이터·PLC·인버터를 각각 끊고, 화면에 `COMM_LOST`가 뜨기까지 걸린 시간을 잰다(3회, 측정 방법과 값을 적는다). 다시 연결해 복구되는지 본다.
5. PLC를 FAULT로 만들어 가상 S1 셀이 멈추고, 다음 차가 S4로 가는지 본다(§7).

결과(통과·실패, 어떻게 확인했는지)는 이 절 아래에 적는다.
