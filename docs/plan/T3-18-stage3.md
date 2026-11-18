# T3-18 / T3-28 Stage3 — 정식 OPC UA 실행 경로

> **이전 구현 기록(e1cdc89).** 실물 상태 구독·코어 동결·최초 수신 대기·standalone 정책은 사용자/PM 합의로 폐기했다. 현재 동작은 [Stage3-2](T3-18-stage3-2.md)가 우선한다. 아래 테스트 159개는 당시 구현의 결과이며 현재 결과가 아니다.

작성: 2026-11-17. 작업 브랜치: feat/T3-18-production-sim.
기준: [T3-41 합의용 초안 v2.1(8cf626e), PR #52](https://github.com/sfaas3-team3/sfaas3-team3/blob/8cf626e/docs/design/das-mapping.md)의 §4.2·§7. 문서는 별도 docs/T3-41-das-mapping 브랜치에 있다. Stage2 상태/사건 노드를 실제 생산 입력에 연결한다.

## 구현 결과

- `python -m production` 기본 출력을 opcua로 변경. `--output mqtt`는 기존 직접 발행 시험용으로 명시 선택한다.
- MQTT 입력: plan/released, fms/task, equip/S1-PLC1/status, equip/Q-CV1/status.
- MqttInput은 MQTT subscribe만 수행한다. callback은 수신 시각/retained 정보와 payload를 유한 큐에 넣고, 생산 owner 루프가 처리한다.
- OpcUaRunner가 코어 advance/drain을 한 번 수행하고 Snapshot/사건 버퍼/heartbeat를 갱신한다. 기존 MQTT 변환·초기 출력 경로는 호출하지 않는다.
- Server/PreviewOnly=false로 정식 입력 연결 경로를 구분한다. Stage2 opcua_preview는 true이며 가짜 AGV를 사용한다.
- 시간 배속은 opcua 경로에서 1배만 허용한다. 사건 ts가 미래로 넘어가거나 실물 입력 시계가 섞이지 않게 한다.
- 시작 실패/입력 큐 초과/연결 시간 초과를 오류로 드러낸다. MQTT 직접 출력으로 자동 전환하지 않는다. 종료 시 입력 클라이언트와 OPC UA 서버를 정리한다.
- 실물 입력은 T3-41 §7대로 S1 STOP/FAULT/관측 불명은 셀 동결, Q-CV1 STOP/FAULT/관측 불명은 Q1~Q3 동결. S1 IDLE은 진행 허용, Q-CV1 IDLE은 운전 여부 불명으로 정지 처리한다(표의 미정 칸에 대한 보수적 구현).
- 실물 상태를 한 번 받은 뒤 실제 5초 무수신이면 동결한다. 기본 OPC UA 실행은 시작 직후 미수신도 동결하며 최초 유효 정상 상태를 기다린다(S1 RUN/IDLE, Q-CV1 RUN). `--standalone`만 최초 미수신 진행을 허용하며, 이 경우에도 한 번 수신 후 단절하면 동결한다. v2 단독 시험 정책과 실제 연동 시작 정책을 명시적으로 나눈다.
- 정지 중 셀/검사에 도착한 차량은 WAIT_EQUIPMENT로 대기한다. START·키트 소비를 만들지 않는다. 진행 중 공정은 남은 시간 보존, 복구 후 이어서 진행한다.
- 실제 PLC/인버터의 가짜 고장·복구 사건을 만들지 않는다. 실제 상태의 MQTT 발행자는 DAS다. S1 필드 합치기도 DAS 책임이다.
- 같은 msg_id는 입력 신선도를 연장하지 않는다. 역순 ts, 오래된 retained 상태, 잘못된 상태값은 정상 RUN으로 적용하지 않는다.
- fms/task의 명시적 leg를 사용한다. 기존 -L1/-L2 형식은 호환용으로만 유지한다. 잘못된 목적지/실패 입력은 상태를 바꾸거나 멱등 키를 선점하지 않는다.

## 실행

저장소 루트 PowerShell:

```powershell
.\.venv-opcua\Scripts\python.exe -m pip install -r simulators/requirements.txt -r simulators/requirements-opcua.txt
$env:PYTHONPATH = 'simulators'
.\.venv-opcua\Scripts\python.exe -B -m production --output opcua --host localhost --port 1883 --opcua-endpoint opc.tcp://127.0.0.1:4840/ontrack/
```

`--duration 30`으로 실제 30초 후 종료 가능. 실제 계획은 MQTT plan/released로 받으며 가짜 AGV를 사용하지 않는다. FMS 결과가 없으면 BF에서 대기하는 것이 정상이다.

실물 없이 계획/FMS 입력만 시험할 때는 위 명령에 `--standalone`을 추가한다. 기본 실행에서 S1과 Q1~Q3가 실물 입력 전 대기하는 것은 정상이다. 메인라인과 S2~S4를 전역 정지시키지는 않는다.

S1-PLC1/Q-CV1은 OPC UA 출력 대상이 아니다. S1-EQ1/EQ2 Snapshot은 차량 정보 전달을 위해 유지하며, DAS가 state/alarm은 실물 PLC 값으로 합친다. 기존 직접 MQTT 모드는 가상 실물 상태를 포함할 수 있어 실물 DAS와 함께 실행하지 않는다.
Q-CV1은 **조립 후 검사 이송 컨베이어 인버터**이며 검사 설비별 인버터가 아니다.

DAS 접속·NodeId·JSON 예시는 [OPC UA 노드 안내](../design/opcua-state-preview.md)를 따른다. 같은 PC의 기본 접속 주소이며 LAN/Docker는 실제 접근 주소를 명시한다. 실물 장비에 직접 접속하거나 쓰지 않는다.

## 실제 검증

환경: Windows, Python 3.14.7 venv, asyncua 2.1.0, paho-mqtt 2.2.0, 로컬 Mosquitto 2.1.2.

```powershell
$env:PYTHONPATH = 'simulators'
$env:MOSQUITTO_EXE = 'C:\mosquitto\mosquitto.exe'
.\.venv-opcua\Scripts\python.exe -B -m unittest discover -s simulators -q
```

- 전체 159개 PASS, 실패/건너뜀 0.
- 신규 실물 입력 9개: 최초 미수신 대기/설비별 독립 복구/키트 미소비/오래된 retained 해제 거부, S1/검사 동결·복구, 고장 중 도착·키트 소비 방지, 실제 시간 무수신, 중복·역순·오래된 retained, 잘못된 입력.
- runner 6개: CLI 기본 실물 대기/명시적 standalone 선택, 기본 CLI opcua 선택, MQTT publish 0건, 입력 큐 초과, 포트 시작 실패/연결 timeout, 종료 정리.
- FMS 입력 2개: 명시적 leg, 목적지 거절 후 정상 재시도, 잘못된 식별자/구간 방어.
- 실제 MQTT/OPC UA 통합 1개: 임시 로컬 포트에 격리 Mosquitto를 띄우고 실제 계획 발행 → OPC UA 차량 등록/BF 사건 읽기 → 가짜 FMS MQTT 픽업/배송 결과 → 셀 Snapshot 읽기 → PLC STOP 입력 반영. MQTT 전체 관측에서 계획/FMS/시험 PLC 입력 이외 생산 출력 토픽이 없는지 확인. 브로커·클라이언트·서버 모두 시험 후 종료.
- 통합 시험의 공정 시간은 실제 배속 대신 시험용 기준정보 cycle 값을 사용했다. 실제 공장 시간이나 성능 측정값이 아니다.
- 브로커 실행 파일/선택 의존성이 없는 환경에서는 해당 연결 시험은 SKIP된다. 위 결과는 설치된 환경에서 실행한 결과다.

## 남은 공동 검증과 제한

- 실제 Node-RED String[]/파일 컨텍스트/재접속 복구, S1 PLC 필드 합치기: NOT_RUN.
- 실제 팀 FMS 앱·AGV와 전체 시나리오, 실물 PLC/인버터: NOT_RUN. 통합 시험의 FMS·설비 입력은 시험 클라이언트가 모사했다.
- 팀 표준 Python 3.11과 Mosquitto 2.0.22: NOT_RUN. 로컬 버전 결과로 대체하지 않는다.
- v2.1은 시뮬레이터 heartbeat 2초, PLC D200 불변 3회(3초)로 판정 기준이 다르다. DAS/OnTrack까지 7초 표시 목표는 측정 전이며 PLC 경로는 DAS 3초+OnTrack 5초로 약 8초와 주기 지연이 생길 수 있다. 원천별 측정·합의가 필요하다. 코어는 MQTT 마지막 유효 입력 이후 5초 기준이며 실제 장비 단절 시각 기준의 5초 보장이 아니다.
- MQTT 입력은 메모리 큐다. 재시작·끊김 중 유실된 비-retained FMS 결과의 자동 복구는 아직 없다. 재시험 시 기존 실행 ID/차량 번호와 FMS 메모리를 함께 초기화하는 절차가 필요하다.
- 사건 버퍼는 최근 256개 메모리로 한정한다. 초과는 gap 검출이며 영속 복구를 보장하지 않는다.
- BF 만차 전체 정지 전파, 일반 모드 재고 음수, 셀 NG 코드 매핑은 기존 후속 항목이다.

## PM과 공동 연결 시험 순서 (아직 미실행)

1. 기본 OPC UA 실행에서 S1/검사 초기 대기, DAS 실물 status 수신 후 해당 공정만 재개하는지 확인한다. STOP/FAULT/단절 후 복구에서도 남은 시간과 키트 소비를 확인한다.
2. S1-EQ1/EQ2는 PLC state/alarm + 시뮬레이터 차체 번호로 합쳐 단일 DAS 발행하고 PLC 단절 시 발행 중단하는지 확인한다. OPC UA에 S1-PLC1/Q-CV1 노드가 없는지 확인한다.
3. Node-RED에서 Buffer(String[])를 읽고 RunId/seq를 파일 컨텍스트에 보존한다. DAS 재시작 후 이어읽기, 중복 msg_id, gap 검출을 확인한다.
4. 시뮬레이터/PLC/인버터를 각각 단절·복구하며 실제 단절 시각→DAS 판정→화면 COMM_LOST까지 원천별 3회 측정한다. 7초는 측정 전 보장하지 않는다.

위 시험은 PM 소유 flows.json/실물 환경에서 함께 수행한다. 로컬 단위·소켓 시험 결과로 대체하지 않는다.
