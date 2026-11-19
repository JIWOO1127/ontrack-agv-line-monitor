# 설비 DAS 사용 가이드 — 생산 OPC UA·실물 PLC·인버터

**가져올 파일: [통합 Flow JSON](../../tools/das/ontrack-das-integrated.json).** 기존 통합본에 기본 차단된 PLC 시연 쓰기 그룹을 추가했다. 원천 주소/매핑 합의는 [PM PR #52](https://github.com/sfaas3-team3/sfaas3-team3/pull/52)를 따른다.

2026-11-18 통합 Flow 기준. 이 문서의 실물 주소·레지스터는 PM 원본과 현재 변환 코드의 설정이며 실제 PLC 프로그램·장비 설정과 일치하는지 연결 전에 확인한다. 현재 사용 중인 개인 Node-RED Flow를 자동으로 덮어쓰지 않는다.

실물 상태의 생산 코어 반영은 11/18 18:50 PM 답변으로 확정됐다. S1-PLC1은 S1, Q-CV1은 Q1~Q3만 STOP/FAULT·수신 후 5초 단절에 동결하며 RUN 복구 시 잔여 시간부터 재개한다. #95 구현이 main에 반영됐으며 해당 코드를 실행할 때 아래 동결·복구 기준을 적용한다. PLC 시연 쓰기는 코어와 읽기 변환 정책을 변경하지 않는다.

생산 시뮬레이터 → OPC UA → 설비 DAS → MQTT → Spring/화면으로 전달한다. AGV는 OPC UA를 거치지 않고 FMS와 MQTT로 통신한다. 재배차·대체 셀 선택은 FMS가 결정한다. #95부터 생산 시뮬레이터도 실물 status를 구독해 S1-PLC1 → S1, Q-CV1 → Q1~Q3만 동결·복구한다. [실물 입력 명세](../design/physical-production-input.md)를 따른다.

현재 PC에서 앱을 함께 켜는 방법은 `C:\dev\ontrack\local-runtime\Start-Local.ps1`이다. 이 실행 도우미·설치 경로는 해당 PC 전용이며 새 PC의 필수 설치를 대신하지 않는다.

| 설정 | 공유 Import 파일 기본값 | 현재 PC의 격리 로컬 스택 |
| --- | --- | --- |
| Node-RED 편집기 | 실행한 Node-RED의 주소(보통 1880) | `http://127.0.0.1:1882` |
| MQTT | `127.0.0.1:1883` | `127.0.0.1:11883` |
| 생산 OPC UA endpoint | `opc.tcp://127.0.0.1:4840/ontrack/` | `opc.tcp://127.0.0.1:14840/ontrack/` |
| DB | DAS가 직접 연결하지 않음 | Spring이 `127.0.0.1:15433/team3` 사용 |

공유 Flow를 현재 격리 스택에 새로 Import하면 MQTT 탭 환경변수를 **11883**, 공통 OPC UA endpoint를 **14840**으로 바꾼다. 실제 현재 PC에 배치한 Flow에는 이미 이 값이 들어 있다. 브로커/시뮬레이터가 다른 PC에 있으면 127.0.0.1을 해당 서버 주소로 바꾼다.

이 파일은 사용자의 시뮬레이터 Flow와 PM의 `flows (1).json`을 합친 것이다. 이전 Flow와 동시에 실행하지 않는다. 탭은 기본 비활성 상태다. 기존 통합본과 노드 ID를 공유하므로 Import 전에 현재 Flow를 Export해 보관하고, 교체 대상과 활성 탭을 확인한다. 실행 중인 개인 userDir에 파일을 자동 복사하지 않는다.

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

이 문서와 `tools/das/ontrack-das-integrated.json`을 전달한다. 기존 개인 Flow를 자동 덮어쓰지 않는다. 배포 파일의 탭 활성 상태와 주소를 확인한다. 이전 단독 DAS는 동시에 실행하지 않는다. 개인 settings.js 전체·인증 정보·시험 폴더는 공유하지 않는다.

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

## 12. PLC D3000 수동 쓰기 — 시연 전용

2026-11-18 20:31 PM 확인: #99의 D3000/D3001 수동 쓰기·원복 시연을 허용하며 이전 임시 쓰기 금지는 해제됐다. 지정된 조작자만 수동 Inject하고 기본 차단·최초 원본 저장·재조회·단일 요청·종료 후 원복을 유지한다. 이 승인은 자동 쓰기나 다른 레지스터 변경으로 확대하지 않는다.

`PLC 수동 쓰기 (시연용·기본 차단)` 그룹은 STOP, IDLE, RUN, FAULT, 원복 버튼을 제공한다. 자동 시작·반복 Inject는 없고 기존 MC 연결 설정을 공유한다. D200은 읽기만 하며 D3002는 쓰지 않는다.

| 버튼 | D3000 | D3001 |
| --- | ---: | ---: |
| STOP | 0 | 0 |
| IDLE | 1 | 0 |
| RUN | 2 | 0 |
| FAULT | 3 | 1 |
| 원복 | 첫 쓰기 직전 값 | 첫 쓰기 직전 값 |

### 현장 사용 순서

1. PLC 담당 입회하에 아래 확인 필요 항목을 확정하고 현재 Flow를 Export해 보관한다.
2. 통합 JSON을 Import하고 MC 접속 대상, MQTT/OPC UA 포트와 활성 탭을 확인한다. 기존 수집 탭을 중복 실행하지 않는다.
3. §1의 `file` 컨텍스트 설정을 적용한다. 없는 저장소가 memory로 대체되면 수동 쓰기는 차단된다.
4. 편집기 맨 위 `OnTrack DAS — 생산·PLC·인버터 통합` **탭 이름**을 더블클릭한다. 편집창 오른쪽 위 톱니바퀴 옆 **목록 모양 버튼**이 환경변수 탭이다. `DAS_PLC_WRITE_ENABLED`의 타입은 **문자열(a-z)**, 값은 따옴표 없는 소문자 `true`로 설정하고 **완료 → Deploy(배포)**한다. Boolean true와 구분한다. 이 변경만으로 PLC에 쓰지 않는다.
5. 원하는 버튼을 한 번 누른다. 최초 요청은 전용 MC Read로 `D3000,3`을 읽고 원본 D3000/D3001을 `flow`의 `file` 저장소 `dasPlcDemoOriginal`에 저장한 뒤 `D3000,2`에 2워드를 쓴다. 후속 버튼은 최초 원본을 덮어쓰지 않는다.
6. `PLC_manual_write_result` Debug의 `VERIFIED`, `values`, `readback`을 확인한다. 성공 응답 뒤 별도 읽기에서 값이 일치해야 VERIFIED다. MQTT_received에서 `S1-PLC1/status`와 S1-EQ1/EQ2의 상태 합치기를 확인한다. FAULT 알람은 `"1"`이다. 쓰기 결과 Function이 MQTT 상태를 직접 만들지 않는다.
7. 시연 종료 후 반드시 **PLC 원래 값으로 복원** 버튼을 누른다. 재조회 검증 성공 후에만 원본 저장값을 지운다. 검증 전에 차단하거나 Node-RED를 종료하지 않는다.
8. `DAS_PLC_WRITE_ENABLED=false`로 되돌려 Deploy한다.

처리 중 다른 클릭은 REJECTED다. 통신 오류·쓰기 거부·재조회 불일치·8초 제한 초과는 FAILED이고 원본을 보존한다. 자동 재시도는 없다. 실패/타임아웃은 PLC 반영 여부가 불확실할 수 있으므로 값과 Debug를 확인한 뒤 원복한다. 파일 컨텍스트는 비동기 디스크 반영이며 예기치 않은 전원 종료 직전 원본이 저장되지 않을 수 있으므로 시연 전 원본 값도 따로 기록한다. 재시작 후에는 같은 userDir·탭·file 저장소와 같은 PLC 연결을 사용해야 원복할 수 있다.

계약 필드는 추가하지 않았으며 `source: MC_3E`를 유지한다. 시험 값이라는 사실은 이 그룹과 Debug 기록으로 구분한다. 통신 단절을 가짜 FAULT로 바꾸지 않는다. FMS의 STOP·통신 만료 처리 여부는 최신 FMS 구현과 공동 검증하며 이 변경에서는 FMS를 수정하지 않았다.

### PLC 담당 확인 필요

- 실제 D3000 의미가 `0=STOP, 1=IDLE, 2=RUN, 3=FAULT`와 같은지.
- 래더가 D3000/D3001을 매 스캔 덮어쓰는지. 그렇다면 PLC 담당이 제공하는 시험용 입력을 사용해야 하며 임의 주소로 바꾸지 않는다.
- RUN 중 외부 쓰기 허용 설정과 D3001 알람 의미.
- 허용 시연 시간대와 원복 책임자.

### 검증 기록 — 2026-11-18

실패하는 시험 10개를 먼저 실행한 후 구현했다. 파일 컨텍스트 누락 차단과 기존 노드 불변 검증을 추가한 새 단위/구조 시험 12개 PASS. 기존 Function·하드웨어·인버터 수동 쓰기 회귀를 포함한 시험 45개 PASS.

localhost MC 3E mock에 실제 Node-RED `Ind MC Read`/`Ind MC Write`를 연결하여 STOP/IDLE/RUN/FAULT의 2워드 쓰기·재조회·원래 PLC 읽기 경로를 통한 MQTT 변환, 원복, 저장값 삭제 후 재원복 차단, 쓰기 거부 후 원본 보존·읽기 지속을 확인했다. 수동 요청 7회 중 거부 시나리오 1회, 자동 쓰기 0회. D3002는 40000을 유지했고 D200/D3002 쓰기는 없었다. 최초 통합 시험은 Node-RED 로딩 대기 25초 초과로 실패해 대기를 75초로 늘린 후 통과했다.

실물 PLC 쓰기·래더 덮어쓰기 여부·실제 FMS/화면 종단 시험은 **실행하지 못함**. 실행 중인 개인 Node-RED는 변경하지 않았다.

후속 사용자 확인: 쓰기 차단 메시지 `REJECTED / manual write disabled`가 표시되어 환경변수 타입·값과 Deploy 순서를 안내했고, 사용자가 설정 후 동작했다고 회신했다. 사용자의 회신만으로 네 상태 전체·원복·FMS 재배정의 현장 시험 완료를 선언하지 않는다.

## 13. 팀원 PC에서 시연 따라 하기

### 파일 받기와 실행 환경

작업 브랜치는 `feat/T3-18-plc-manual-write`다. 팀원은 개인 작업을 보존한 checkout에서 다음 명령으로 받는다. main 머지 전에는 이 브랜치의 JSON을 사용한다.

```powershell
git fetch origin
git switch --track origin/feat/T3-18-plc-manual-write
```

공유할 파일은 `tools/das/ontrack-das-integrated.json`이다. §1의 패키지·file 컨텍스트를 준비하고 [기본 실행 가이드](../GUIDE.md)에 따라 DB·MQTT·Spring·FMS·프론트엔드를 실행한다. 승재 PC의 `C:\dev\ontrack\local-runtime` 도우미는 Git에 포함된 공통 실행기가 아니므로 다른 PC에 있다고 가정하지 않는다. Java 코드를 갱신했다면 해당 checkout에서 다시 빌드한 JAR를 사용한다.

Flow 파일 적용은 [Install-Flow.ps1](../../tools/das/Install-Flow.ps1)로 묶었다. PLC 원복을 완료하고 Node-RED를 정상 종료한 후 저장소 루트에서 아래 명령을 실행한다. 전용 DAS userDir의 flows.json을 백업 후 통째로 교체하므로 개인의 다른 Flow가 있는 폴더에 사용하지 않는다.

```powershell
.\tools\das\Install-Flow.ps1 -UserDir "$env:USERPROFILE\.node-red-ontrack"
```

승재 PC 전용 통합 환경의 적용 명령은 다음과 같다.

```powershell
.\tools\das\Install-Flow.ps1 -UserDir 'C:\dev\ontrack\local-runtime\node-red' -MqttPort 11883 -OpcUaEndpoint 'opc.tcp://127.0.0.1:14840/ontrack/'
```

`-WhatIf`를 붙이면 파일 변경 없는 미리보기다. 기존 Flow는 `flow-backups/`에 보관하고 settings.js·credentials·context는 유지한다. settings.js가 없을 때만 최소 설정을 생성한다. 대상 Node-RED 또는 지정 편집기 포트가 사용 중이면 중단하며 앱을 자동 종료하지 않는다. 의존성 설치와 기존 settings.js의 file 컨텍스트 확인은 §1대로 한다. 패키지·설정이 준비됐다면 스크립트가 출력하는 명령으로 Node-RED를 켠다. 이 스크립트로 적용할 경우 아래 수동 Import 과정은 생략한다. PLC 쓰기 허용은 매번 기본 false이며 §12의 수동 설정이 필요하다.

팀원 PC에서 Node-RED만 켜는 예시다. `--userDir`에는 실제 패키지와 settings.js를 준비한 개인 DAS 폴더를 넣는다. 예시 폴더를 자동으로 기존 폴더와 합치지 않는다.

```powershell
node-red --userDir "$env:USERPROFILE\.node-red-ontrack" --port 1882
```

편집기는 `http://127.0.0.1:1882`다. 이 명령만으로 MQTT·생산 시뮬레이터·Spring/FMS가 함께 실행되지는 않는다.

Import → 파일 선택 → 통합 JSON을 가져오고, 탭의 비활성 설정을 해제한다. 기존 수집 Flow는 중지하고 다음 접속 대상을 맞춘다.

| 항목 | 공유 JSON 기본값 | 승재 PC 통합 데모 |
| --- | --- | --- |
| 탭 `DAS_MQTT_HOST` / `DAS_MQTT_PORT` | 127.0.0.1 / 1883 | 127.0.0.1 / 11883 |
| 공통 OPC UA endpoint | opc.tcp://127.0.0.1:4840/ontrack/ | opc.tcp://127.0.0.1:14840/ontrack/ |
| 공통 PLC MC 연결 | 192.168.0.50:8003、TCP/3E/Q/Binary | 같은 실물 주소 |
| 프론트엔드 개발 서버 | 프로젝트 실행 설정에 따름 | http://127.0.0.1:5173 |

브로커·시뮬레이터가 다른 PC이면 127.0.0.1을 그 PC 주소로 바꾼다. PLC 담당과 같은 포트의 동시 접속 가능 여부를 확인하고 여러 DAS가 같은 원천 토픽을 발행하지 않도록 한 수집본만 활성화한다.

생산·AGV 시뮬레이터를 수동 실행할 때는 checkout 루트에서 터미널 두 개를 사용한다. 아래 포트는 공유 JSON 기본값이다. 기존 도우미가 이미 실행한 프로세스와 중복 실행하지 않는다.

```powershell
cd simulators
python -m production --output opcua --host 127.0.0.1 --port 1883 --opcua-endpoint opc.tcp://127.0.0.1:4840/ontrack/ --ng-rate 0 --seed 42
```

```powershell
cd simulators
python -m agv --host 127.0.0.1 --port 1883
```

승재 PC에서는 기존 [로컬 데모 실행](local-demo.md)대로 `& C:\dev\ontrack\local-runtime\Start-Local.ps1`을 실행하면 Node-RED도 1882에서 함께 실행된다. 도우미는 기존 flows.json을 보존하므로 새 쓰기 그룹이 없다면 현재 Flow를 Export한 후 새 JSON으로 교체하고 포트를 11883/14840으로 맞춰야 한다. 프로그램 이름만 `node-red`로 실행해 다른 userDir을 열지 않는다.

### PLC부터 FMS까지 확인

1. PLC 읽기가 정상이고 D200 값이 주기적으로 변하는지 확인한다. §12대로 문자열 환경변수 true를 적용한다.
2. `PLC STOP`, `PLC IDLE`, `PLC RUN`, `PLC FAULT` Inject의 **왼쪽 사각형 버튼**을 한 번씩 누른다. 매번 `PLC_manual_write_result`의 `VERIFIED`와 `readback`을 확인한 뒤 다음 버튼을 누른다.
3. `MQTT_received`에서 `ontrack/v1/equip/S1-PLC1/status`와 `S1-EQ1/status`, `S1-EQ2/status`의 상태를 확인한다. FAULT에서는 `alarm_code="1"`, current_body_no는 PLC 원천에서 null이다. 상태만 보고 싶으면 Debug의 노드 필터를 사용하고 다른 raw Debug는 끈다.
4. 프론트 S1 상태도 함께 변하는지 확인한다. 화면 반영까지 성공한 상태와 D3000 쓰기 성공을 각각 기록한다.
5. FMS 시험은 **PASSENGER 계획**을 발행하고 S4를 비워 둔다. RUN에서 정상 배정을 확인하고, 다음 차량이 목적 셀을 배정받기 **전** FAULT로 바꾼다. 신규 작업의 S4 배정과 `REASSIGN_CELL_FAULT`를 확인한다. 상태 버튼 자체가 운송 작업을 생성하는 것은 아니다.
6. 확인 당시 main FMS `StatusParsers.EquipStatus.faulted()`는 FAULT만 장애로 본다. STOP을 눌러 S4로 우회하지 않는 것을 곧바로 DAS 오류로 판정하지 않는다. 이미 목적지가 정해진 작업의 자동 변경과 통신 만료 처리는 사용하는 FMS 버전의 정책을 따로 확인한다. S4 점유·고장이면 NO_CELL 대기할 수 있다.
7. `PLC 원래 값으로 복원`에서 `VERIFIED / original restored`를 확인하고 환경변수를 문자열 false로 되돌려 Deploy한다.

FMS 출력을 화면과 함께 확인하려면 MQTT 구독기를 별도 터미널에서 실행한다. 아래는 Mosquitto가 설치된 승재 PC 예시이며 다른 PC는 실행 파일 경로·브로커 주소·포트를 바꾼다.

```powershell
& C:\mosquitto\mosquitto_sub.exe -h 127.0.0.1 -p 11883 -t 'ontrack/v1/fms/assignment' -t 'ontrack/v1/fms/task' -v
```

| Debug 결과 | 확인할 것 |
| --- | --- |
| REJECTED / manual write disabled | 통합 Flow 탭의 환경변수 이름·문자열 a-z·소문자 true·Deploy 여부 |
| REJECTED / another request is in progress | 이전 요청의 결과를 기다리고 연속 클릭하지 않음 |
| FAILED / file context unavailable | settings.js의 file 저장소 설정 및 재시작 여부 |
| FAILED / readback mismatch | 담당자와 래더 덮어쓰기·실제 레지스터 의미 확인, 저장된 원본 보존 |
| FAILED / MC request failed 또는 timeout | PLC 접속·쓰기 허용·Debug 점검, 실제 반영 여부 확인 후 원복 |

시험 결과에는 버튼, D3000/D3001 재조회 값, PLC/S1-EQ MQTT 상태, 프론트 상태, FMS task_id·목적지·reason, 원복 결과를 따로 적는다. 이번 공유에는 코드와 mock 시험 결과만 포함하며 팀원 PC 종단 시험은 각자 실행해 기록한다.
