# 설비 DAS 사용 가이드 — 생산 OPC UA·실물 PLC·인버터

**가져올 파일: DAS 담당 서지우님이 확정해 전달한 통합 Flow JSON.** 이 문서 PR은 Flow JSON을 포함하지 않는다. 원천 주소/매핑 합의는 [PM PR #52](https://github.com/sfaas3-team3/sfaas3-team3/pull/52)를 따른다.

2026-11-18 통합 Flow 기준. 이 문서의 실물 주소·레지스터는 PM 원본과 현재 변환 코드의 설정이며 실제 PLC 프로그램·장비 설정과 일치하는지 연결 전에 확인한다. 현재 사용 중인 개인 Node-RED Flow를 자동으로 덮어쓰지 않는다.

실물 상태의 생산 코어 반영은 11/18 18:50 PM 답변으로 확정됐다. S1-PLC1은 S1, Q-CV1은 Q1~Q3만 STOP/FAULT·수신 후 5초 단절에 동결하며 RUN 복구 시 잔여 시간부터 재개한다. #95 구현이 main에 반영됐으며 해당 코드를 실행할 때 아래 동결·복구 기준을 적용한다. 이 문서 PR에서 실행 코드·DAS Flow를 바꾸지 않는다.

생산 시뮬레이터 → OPC UA → 설비 DAS → MQTT → Spring/화면으로 전달한다. AGV는 OPC UA를 거치지 않고 FMS와 MQTT로 통신한다. 재배차·대체 셀 선택은 FMS가 결정한다. #95부터 생산 시뮬레이터도 실물 status를 구독해 S1-PLC1 → S1, Q-CV1 → Q1~Q3만 동결·복구한다. [실물 입력 명세](../design/physical-production-input.md)를 따른다.

현재 PC에서 앱을 함께 켜는 방법은 `C:\dev\ontrack\local-runtime\Start-Local.ps1`이다. 이 실행 도우미·설치 경로는 해당 PC 전용이며 새 PC의 필수 설치를 대신하지 않는다.

| 설정 | 공유 Import 파일 기본값 | 현재 PC의 격리 로컬 스택 |
| --- | --- | --- |
| Node-RED 편집기 | 실행한 Node-RED의 주소(보통 1880) | `http://127.0.0.1:1882` |
| MQTT | `127.0.0.1:1883` | `127.0.0.1:11883` |
| 생산 OPC UA endpoint | `opc.tcp://127.0.0.1:4840/ontrack/` | `opc.tcp://127.0.0.1:14840/ontrack/` |
| DB | DAS가 직접 연결하지 않음 | Spring이 `127.0.0.1:15433/team3` 사용 |

공유 Flow를 현재 격리 스택에 새로 Import하면 MQTT 탭 환경변수를 **11883**, 공통 OPC UA endpoint를 **14840**으로 바꾼다. 실제 현재 PC에 배치한 Flow에는 이미 이 값이 들어 있다. 브로커/시뮬레이터가 다른 PC에 있으면 127.0.0.1을 해당 서버 주소로 바꾼다.

이 파일은 사용자의 시뮬레이터 Flow와 PM의 `flows (1).json`을 합친 것이다. 이전 `ontrack-das-flow.json`과 동시에 실행하지 않는다. Import 시 기존 탭을 덮어쓰지 않으며 새 탭은 비활성 상태다.

## 1. 필요한 노드 준비

Node-RED의 User directory에서 필요한 패키지만 설치한다. 이미 같은 버전이 있으면 다시 설치할 필요 없다.

```powershell
npm install --save-exact node-red-contrib-opcua@0.2.355 node-red-contrib-modbus@5.62.1 node-red-tienho-mcprotocol@2.0.0 mqtt@5.15.2
```

Node-RED의 `settings.js`에서 `module.exports = { ... }` 내부에 다음 설정을 둔다. 같은 속성을 중복해서 추가하지 않는다. 다른 Flow의 기존 컨텍스트 저장소는 유지하면서 `file`을 추가한다.

```javascript
functionExternalModules: true,
contextStorage: {
    default: { module: "memory" },
    file: {
        module: "localfilesystem",
        config: { flushInterval: 1 }
    }
},
```

설정이나 패키지를 바꿨다면 Node-RED를 재시작한다. `mqtt`는 사건의 QoS 1 수신 확인(PUBACK)을 받은 뒤 처리 위치를 저장하기 위한 Function 모듈이다.

## 2. Import하고 주소 확인

1. 메뉴 → Import → **`ontrack-das-integrated.json`** 선택.
2. 기존 **시뮬레이터 시험 탭**, **시뮬레이터 단독 DAS 탭**, **PM 원본 실물 수집 탭** 중 실행 중인 것은 비활성화한다. 통합본에 같은 수집·발행이 모두 있으므로 중복 실행하지 않는다.
3. 새 탭 **OnTrack DAS — 생산·PLC·인버터 통합**에서 아래 주소를 확인한다.

| 연결 | 기본값/위치 |
| --- | --- |
| MQTT | 탭 환경변수 `DAS_MQTT_HOST=127.0.0.1`, `DAS_MQTT_PORT=1883` |
| OPC UA | Client의 공통 endpoint: `opc.tcp://127.0.0.1:4840/ontrack/` |
| PLC | `실물 PLC MC 3E (PM 주소)`: `192.168.0.50:8003`, TCP / 3E / Q / Binary |
| 인버터 | `실물 인버터 Modbus TCP (PM 주소)`: `192.168.0.100:502`, unit 1 |

개인 MQTT 브로커를 1884로 실행했다면 **탭 환경변수 `DAS_MQTT_PORT`를 1884로 바꾼다.** 다른 PC/Docker에서 실행하면 localhost를 실제 접속 대상 주소로 바꾼다. MQTT 설정은 상태/data Out·모니터 In·PLC 구독·사건 Function이 함께 사용한다. 현재 파일은 무인증 MQTT용이다.

4. **OnTrack DAS — 생산·PLC·인버터 통합** 탭만 활성화하고 Deploy한다.
5. 같은 통합 탭 오른쪽의 **검사 컨베이어 수동 제어** 구역에서 운전·정지·주파수 버튼을 사용한다. 네 버튼 모두 **클릭할 때만 실행**한다. Deploy 시 자동 실행과 주기 반복은 없다. 이전 버전의 비활성 보관 탭은 이번 파일에 포함하지 않는다. 이미 가져온 옛 탭이 빈 탭으로 남으면 삭제해도 된다.

| Inject 버튼 | PM 원본 명령 | 용도 |
| --- | --- | --- |
| 설정 주파수 50 Hz | 주소 4에 5000 쓰기 | 주파수 설정 |
| 설정 주파수 0 Hz | 주소 4에 0 쓰기 | 주파수 0 설정 |
| 검사 컨베이어 정지 | 주소 5에 5057 쓰기 | 운전 정지 지령 |
| 검사 컨베이어 운전 | 주소 5에 5058 쓰기 | 운전 지령 |

쓰기는 수집부와 같은 인버터 연결과 **Unit ID 1**을 사용한다. 주파수 설정과 운전 지령은 별개다. 운전 복구를 보려면 유효한 주파수가 설정되어 있어야 한다. 이번 검증에서 이 버튼들은 localhost 시험 서버에만 실행했으며 실제 인버터에는 실행하지 않았다.

## 3. 실행해서 확인할 것

생산 시뮬레이터는 **`--output opcua`**로 실행한다. 실물 PLC·인버터에 접속할 수 있는 현장 네트워크를 사용한다. Inject는 자동 시작한다.

수동 실행 시 저장소 루트에서 아래 명령을 사용한다. 두 터미널로 나누고 포트는 사용하는 브로커/Flow와 동일하게 맞춘다. 이미 로컬 실행 도우미로 시작했다면 중복 실행하지 않는다.

```powershell
$env:PYTHONPATH = "$PWD\simulators"
python -m production --output opcua --host 127.0.0.1 --port 11883 --opcua-endpoint opc.tcp://127.0.0.1:14840/ontrack/ --seed 42
```

```powershell
$env:PYTHONPATH = "$PWD\simulators"
python -m agv --host 127.0.0.1 --port 11883 --handling-mode explicit
```

AGV의 explicit 모드는 새 FMS pick/drop 연동용이다. 아직 노드 액션을 보내지 않는 기존 FMS에는 기본 auto 모드를 사용한다. 자세한 형식은 [AGV 연동 계약(PR #89)](https://github.com/sfaas3-team3/sfaas3-team3/blob/feat/T3-18-agv-core/docs/design/agv-order-execution.md)을 따른다.

1. `namespace URI → index`가 초록인지 확인한다. index는 자동 탐색한다.
2. `PLC D200 검증 → 상태 읽기`에 D200 값이 표시되는지 확인한다.
3. `MQTT_received`에서 아래 원천 메시지가 나오는지 확인한다.

```text
ontrack/v1/equip/S1-PLC1/status
ontrack/v1/equip/S1-PLC1/data
ontrack/v1/equip/Q-CV1/status
ontrack/v1/equip/Q-CV1/data
```

4. 이어서 `S1-EQ1/status`, `S1-EQ2/status`가 PLC의 RUN/STOP/FAULT와 같은지 확인한다. 차체 번호는 각 OPC UA Snapshot에서 가져온다. PLC가 없으면 이 두 상태는 발행하지 않는다.
5. 시뮬레이터의 나머지 설비/라인 상태와 vehicle/event·equip/event도 같은 브로커로 들어오는지 확인한다.

| 범위 | 정상 연결 시 토픽 수 |
| --- | --- |
| 시뮬레이터 설비 상태 | 19개 — S1-EQ1/EQ2는 PLC 필드 합치기 포함 |
| 실물 설비 상태 | 2개 — S1-PLC1, Q-CV1 |
| 라인 상태 | 7개 — IN, M1~M5, BF |
| 실물 측정값 data | 2개 — S1-PLC1, Q-CV1 |

`changed_debug`는 발행 전 변경값, `MQTT_received`는 실제 브로커 수신값이다. 전체 메시지를 보려면 `mqtt_raw_debug`를 켠다. 측정값은 D200 등 값이 바뀔 때도 Debug에 표시되므로 필요하면 Debug를 끈다. Stock/OutCount/SimTime/PreviewOnly/Heartbeat는 MQTT로 보내지 않는다.

## 4. 연결 구조

```text
생산 OPC UA → 공통 상태 변환 ────────────────┐
PLC D200 → D3000~D3002 → status/data 변환 ───┼→ 공통 JSON → 공통 MQTT Out
인버터 40005~40010 → status/data 변환 ──────┘

MQTT S1-PLC1/status 구독 → S1-EQ1/EQ2 필드 합치기 → 위 공통 출력

OPC UA 사건 Buffer → 일관 읽기 → 사건별 QoS1 발행 → PUBACK 후 파일 커서 저장
```

- 공통 MQTT Out은 `msg.topic`을 사용하고 QoS 1이다. `msg.retain`을 따라 **status=true, data=false**를 구분한다. 사건은 별도 PUBACK Function에서 retain=false로 발행한다.
- 실물 S1-PLC1·Q-CV1 원천 토픽은 통합된 실물 수집부가 발행한다. 시뮬레이터에서 만들지 않는다.
- S1-EQ1/EQ2의 최종 state/alarm은 PLC, body는 시뮬레이터다. #95부터 생산 코어도 두 실물 status를 받아 해당 구역의 작업 시간을 동결·복구한다. 배차 판단이나 실물 제어 명령은 추가하지 않는다.

## 5. PM 원본에서 보완한 부분

| 항목 | 통합본 |
| --- | --- |
| MQTT 주소 앞 탭 문자 | 제거하고 공통 설정으로 통합 |
| 메시지 ID | `RED.util.generateId()`의 짧은 문자열을 UUIDv4로 교체 |
| PLC 읽기 순서 | D200·D3000 동시 요청 → D200 성공 확인 후 D3000 읽기 |
| D200 실패/고정 | 읽기 실패·잘못된 값·3회 고정이면 원천 발행과 S1 합치기 캐시 중단 |
| MC INT16 | WORD의 음수 표현을 unsigned 16비트로 정규화해 D200·카운터 오판 방지 |
| 상태 코드 오류 | 알 수 없는 코드를 STOP으로 대체하지 않고 발행 보류 |
| MQTT 출력 | 각자 Out 두 개 → 기존 시뮬레이터의 공통 JSON/MQTT로 합침 |
| 디버그 | PM의 매초 raw Debug는 제외하고 공통 변경 감지·raw Debug 사용 |
| 수동 쓰기 | 통합 탭에서 버튼 4개 사용. 자동 실행/반복 없음. 원본의 빈값·9로 달랐던 Unit ID는 수집부와 같은 1로 통일 |

PM의 실물 주소/레지스터/주기는 유지했다. 인버터 `output_a = r[4]/10`은 PM 원본에도 **미확인** 표시가 있어 그대로 보존했다. 이 필드의 실제 주소와 스케일, 트립 레지스터는 현장에서 확인해야 한다. 트립 주소를 가정해 FAULT를 만들지 않았다.

## 6. 끊김·복구 시험

### 검사 컨베이어 정지 시나리오

1. 인버터가 운전 중이고 `Q-CV1/status.state=RUN`인지 확인한다.
2. **검사 컨베이어 정지** 버튼을 누른다.
3. 실제 주파수가 0이 된 뒤 `Q-CV1/status.state=STOP`, data의 `output_hz=0`인지 확인한다.
4. FMS와 화면이 정지 상태를 받는지 확인한다. #95 코드에서는 Q-CV1 STOP/FAULT에 따라 Q1~Q3 작업 시간이 동결되고 RUN 복구 후 잔여 시간부터 재개된다. 메인·조립 셀은 독립 진행한다.
5. 유효한 주파수를 설정한 후 **검사 컨베이어 운전** 버튼을 눌러 RUN 복구를 확인한다.

현재 코드는 주파수로 RUN/STOP을 판정한다. **정지 버튼은 STOP 시나리오**이며, FAULT로 발행하지 않는다. 실제 트립 고장 시나리오를 FAULT로 표시하려면 트립 레지스터 확인과 해당 매핑이 추가로 필요하다. 전원을 꺼 통신까지 끊으면 COMM_LOST 시나리오다.

### 원천 끊김·복구

1. PLC D200이 매초 바뀌는지 확인한다. 3회 연속 같거나 MC 읽기가 실패하면 PLC status/data를 보내지 않고 S1 합치기 캐시도 폐기한다. 복구하면 다시 보낸다.
2. PLC status MQTT 수신이 5초 끊기는 경우에도 S1-EQ1/EQ2 발행을 멈춘다. 이 시간은 탭 환경변수 `DAS_PLC_STALE_MS=5000`이다.
3. 인버터 Modbus 읽기가 실패하면 해당 status/data를 보내지 않는다. #95 생산 코어는 한 번 유효 수신한 Q-CV1 status가 5초 끊기면 Q1~Q3만 동결한다. PLC·조립 셀 등 나머지는 독립 진행한다.
4. 시뮬레이터 Heartbeat가 2초 동안 바뀌지 않으면 가상 설비·라인 상태 발행을 멈춘다. 실물 PLC·인버터 수집은 계속한다.
5. 복구 후 각 원천 메시지가 다시 오는지 확인한다. 화면 COMM_LOST 7초 목표는 실물·Spring·화면을 연결해 별도 측정한다.

사건은 파일 커서로 이어 보낸다. Node-RED 강제 종료 시 파일 저장 직전 사건이 재전송될 수 있지만 같은 UUIDv5(RunId, seq)를 사용한다. 256개 버퍼 초과 시 누락 구간을 경고하고 남은 사건부터 처리한다.

## 7. 공유

이 문서와 DAS 담당자가 확정한 통합 JSON을 전달한다. 이 PR에는 JSON이 없으며 기존 개인 Flow를 자동 덮어쓰지 않는다. 배포 파일의 탭 활성 상태와 주소를 확인한다. 이전 단독 DAS는 동시에 실행하지 않는다. 개인 settings.js 전체·인증 정보·시험 폴더는 공유하지 않는다.

로컬 실행 포트 구분·NG 시연 설정은 [로컬 데모 안내](local-demo.md)를 따른다. 개인 시험 Flow(1881)와 통합 데모 Flow(1882)는 서로 다른 userDir이다.

노드 패키지: [Modbus](https://flows.nodered.org/node/node-red-contrib-modbus), [MC Protocol](https://flows.nodered.org/node/node-red-tienho-mcprotocol). 파일 컨텍스트와 외부 Function 모듈 설정은 [Node-RED 공식 문서](https://nodered.org/docs/user-guide/writing-functions#loading-additional-modules)를 따른다.

## 8. 실물 PLC — D200과 D3000은 별개

`PLC D200 heartbeat 읽기`를 더블클릭하고 연결 옆 연필을 누르면 공통 MC 연결을 편집할 수 있다. IP `192.168.0.50`, port `8003`, TCP, 3E, Q, Binary(ASCII 꺼짐)를 실제 PLC Ethernet 설정과 맞춘다. 같은 연결을 두 읽기 노드가 공유한다. 이 값은 PLC에 설정하는 명령이 아니라 Node-RED의 접속 대상이다.

| 읽기 노드/주소 | 현재 Flow의 의미 |
| --- | --- |
| `D200` | heartbeat. PLC가 계속 바꾸는 WORD. 상태 코드가 아님 |
| `D3000,3`의 첫 값 D3000 | 0=STOP, 1=IDLE, 2=RUN, 3=FAULT |
| 두 번째 값 D3001 | 알람 코드. 0이면 null |
| 세 번째 값 D3002 | 카운트 |

**D200을 D3000으로 교체하지 않는다.** `1초 Inject → D200 읽기 → heartbeat 검증 → D3000,3 읽기 → status/data 변환` 순서다. D200이 바뀌지 않거나 읽기에 실패하면 뒤의 상태 발행도 중단된다. 일정 증가값만 허용하는 검사는 아니지만 반복값이 있으면 고정 판정에 걸릴 수 있으므로 주기적으로 확실하게 바뀌는 카운터가 적합하다.

실물 PLC가 `0=정지, 1=운전`으로 작성돼 있다면 현재 변환과 다르다. D3000=1이 현 Flow에서는 IDLE이므로, 담당자와 레지스터 의미를 확정하고 **상태 변환 Function**을 맞춘다. 확인 없이 1을 운전으로 가정하거나 D200을 설비 상태에 사용하지 않는다.

연결 점검은 다음 명령으로 가능하다(포트 연결만 확인하며 실제 MC 읽기 성공을 보장하지 않는다).

```powershell
Test-NetConnection 192.168.0.50 -Port 8003
Test-NetConnection 192.168.0.100 -Port 502
```

PLC가 연결됐는데 값이 안 나오면 D200 읽기 노드 출력에 임시 Debug를 붙여 `완전한 msg 객체`를 보고, D200이 바뀌는지 확인한다. 이어 D3000 읽기 출력이 세 값의 배열인지 확인한다. `MQTT_received`에서는 S1-PLC1/status의 current_body_no가 null인지 확인한다. S1-EQ1/2의 body는 OPC UA 값이며 실물 PLC의 점유 값이 아니다.

## 9. 최소 연결 시험과 Debug 사용

1. `mqtt_raw_debug`를 켜 초기 메시지 전체를 확인한다. 변경 감지 Debug만 쓰면 같은 값이 반복 수신될 때 보이지 않는다. Debug 출력 설정은 완전한 msg 객체가 확인하기 쉽다.
2. 계획 발행 전 가상 설비 상태가 들어오고 유휴 설비의 current_body_no가 null인지 확인한다. 초기부터 예전 차체가 보이면 아래 초기화를 사용한다.
3. 계획 CSV를 업로드·발행하고 한 body_no를 정한다. `ontrack/v1/vehicle/event`의 같은 body_no로 BODY_REGISTERED와 STEP ARRIVE/START/END를 확인한다. 설비 status에서도 같은 차체의 RUN 상태를 확인한다. 짧은 상태는 화면으로 놓칠 수 있으므로 사건을 함께 본다.
4. S1-PLC1 상태와 S1-EQ1/EQ2 state가 일치하는지 확인한다. 실물이 RUN이면 D3000=2인지 확인한다. STOP/FAULT를 서로 바꿔 발행하지 않는다. FMS가 STOP에도 장애로 반응할지는 FMS 정책과 함께 검증한다.
5. 실물 수집의 분리 시험은 §6 순서대로 한다. 인버터 STOP, 통신 단절 COMM_LOST, 실제 트립 FAULT를 같은 사건으로 취급하지 않는다.
6. 사건을 발생시킨 뒤 Node-RED를 정상 재시작한다. 같은 RunId에서 파일 커서 이후로 이어지는지 확인한다. MQTT 재수신은 중복될 수 있으므로 msg_id 중복 저장 여부도 백엔드에서 확인한다.

평상시에는 raw Debug를 끄고 changed_debug·MQTT_received만 필요한 만큼 켠다. 대량 출력 중 한 차량을 찾으려면 별도 Function에 `return msg.payload?.body_no === '확인할 차체번호' ? msg : null;`을 넣어 **JSON 객체로 변환된 사건 분기**에 붙인다. MQTT 문자열을 직접 넣는 위치라면 먼저 JSON 노드로 JavaScript 객체로 변환한다. 설비 상태는 body_no 대신 current_body_no 필드다.

## 10. 이전 시험 기록 초기화

현재 PC용 [초기화 명령·보존 범위(PR #93)](https://github.com/sfaas3-team3/sfaas3-team3/blob/feat/T3-18-local-test-tools/tools/local/README.md)를 따른다. 순서는 로컬 앱 종료(DB 유지) → Reset-Local.ps1 -Apply → 재시작 → 브라우저 새로고침 → 새 계획 업로드/발행이다. DB/Flow/계정 전체를 삭제하는 방식이 아니다. 개인 Node-RED나 공유 서버에는 이 도우미를 적용하지 않는다.

## 11. 이번 문서의 검증 범위

주소·상태 매핑은 배포 중인 통합 JSON과 변환 Function을 직접 대조했다. 실물 PLC 프로그램의 D3000 의미, 인버터 전류/트립 주소, FMS의 STOP 처리, 종단 지연 시간은 현장 공동 확인 항목이다. 이전 로컬 MC/Modbus mock 시험 통과를 실제 장비 종단 시험 완료로 간주하지 않는다. 이번 문서화 과정에서는 실물에 쓰기 명령을 실행하지 않았다.

2026-11-18 확인: 기존 통합 납품본의 Function·하드웨어 변환 회귀 51개 PASS. 저장소 Import 파일과 납품본 SHA-256 일치, 134개 노드의 ID·배선 대상·기본 탭 비활성 확인, 새 문서의 상대 링크 확인. 초기화 도우미는 PR #93에서 V6/기존 스키마 계획 및 실행 거부 시험 7개와 실제 DB 읽기 전용 미리보기를 통과했다. 실제 초기화는 미실행이다.
