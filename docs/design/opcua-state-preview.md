# T3-28 stage2 — 설비별 OPC UA 상태 연결 시험

현행 출력 정본: [시뮬레이터 출력 명세](simulator-output.md). 변수 주소는 실제 NodeId(점으로 연결한 문자열) 기준이며 OnTrackFactory는 Browse 루트다.

최신 역할 결정: [Stage3-2](../plan/T3-18-stage3-2.md). 실물 상태 구독/가상 코어 동결 없음.

상태: T3-41 합의용 초안 v2(3f38d37, PR #52) 노드 안내. Stage2 미리보기 외에 [Stage3 MQTT 입력 실행 경로](../plan/T3-18-stage3.md)가 구현됐다. 실제 Node-RED/실물 공동 시험은 대기다.

## 제공 범위

- OPC UA 서버 1개, 설비별 읽기 전용 노드. 전체 설비를 담은 단일 JSON 노드는 사용하지 않는다.
- 가상 대표 설비 19개: IN~BF 8개, S1~S4 EQ1/EQ2 8개, Q1~Q3 3개.
- 실제 S1-PLC1, Q-CV1, 충전기 노드는 만들지 않는다.
- S1-EQ1/EQ2도 이 미리보기 시험에서는 가상 상태다. 정식 경로도 Stage3-2 합의에 따라 실물 상태를 구독하지 않는다. S1 status 발행 시 DAS가 state/alarm은 PLC, current_body_no는 이 Snapshot에서 합친다. PLC 단절 시 두 설비 발행도 중단한다.
- 라인 7개 및 셀·키트별 재고를 제공한다. 셀 전체 타이머는 기존 모델을 유지한다.
- 실행기는 MQTT를 사용하지 않고 명시한 시험 계획과 가짜 AGV로 상태·시험 사건 버퍼를 만든다. 정식 시연/생산 경로로 사용하지 않는다.
- `python -m production --output opcua`는 Stage3에서 구현된 실제 MQTT 입력 경로다. 실물 연결 여부와 무관하게 가상 공정을 진행하며 입력은 계획/FMS 결과뿐이다. 이 문서의 opcua_preview 명령은 가짜 AGV를 쓰는 별도 연결 시험 도구다.

## 설치와 실행 (PowerShell, 저장소 루트)

```powershell
python -m venv .venv-opcua
.\.venv-opcua\Scripts\python.exe -m pip install -r simulators/requirements-opcua.txt
$env:PYTHONPATH = 'simulators'
.\.venv-opcua\Scripts\python.exe -B -m production.opcua_preview --spec CARGO --qty 1
```

- 기본 endpoint: `opc.tcp://127.0.0.1:4840/ontrack/`
- namespace URI: `urn:ontrack:production-sim`
- 보안: None, Anonymous. 외부 클라이언트 쓰기는 거부한다.
- 같은 PC에서 접속 시험하는 기본값이다. 다른 PC/Node-RED 컨테이너에서 접속하려면 실제 네트워크 구성을 확인하고 `--endpoint`를 명시한다. 컨테이너의 localhost는 시뮬레이터 PC를 뜻하지 않는다.
- `--spec`을 생략하면 차량 투입 없이 초기 상태만 제공한다.
- `--duration 30`은 실제 30초 후 정상 종료한다. 생략하면 Ctrl+C로 종료한다.
- `--fault S2-EQ1@120+30`처럼 기존 고장·공급·초기 재고 옵션을 사용할 수 있다.
- 미리보기 `--time-scale`은 공정에만 적용하며 heartbeat는 실제 시간 기준이다. 정식 통합 시험은 기존 계약대로 1배다.

두 번째 터미널에서 읽기:

```powershell
$env:PYTHONPATH = 'simulators'
.\.venv-opcua\Scripts\python.exe -B -m production.opcua_probe --equipment S2-EQ1 --equipment S2-EQ2
```

실행이 끝나면 서버도 닫힌다. 이 문서를 작성하기 위한 시험 서버는 계속 실행해 두지 않았다.

## Node-RED에 지정할 주소

실제 Browse 시작은 `Objects → OnTrackFactory`다. 아래는 그 아래 상대 경로다.
문자열 NodeId는 상대 경로의 `/`를 `.`으로 바꾼다. ns 번호는 서버의 namespace URI를 찾아 해석한다.

예: `OnTrackFactory/Equip/S2-EQ1/Snapshot`의 NodeId는 `ns=<찾은 번호>;s=Equip.S2-EQ1.Snapshot`.
`OnTrackFactory`는 Browse 루트이며 NodeId 접두사에 다시 붙이지 않는다. 이는 T3-41 제안의 연결 시험 규칙으로 최종 태그 합의 시 조정할 수 있다.

| 상대 경로 | 타입 | 의미 |
|---|---|---|
| Equip/{equip_id}/Snapshot | String(JSON) | DAS 수집 대상. 설비별 전체 status + rev + t |
| Line/{zone_id}/Snapshot | String(JSON) | DAS 수집 대상. 구역별 전체 line status + rev + t |
| Equip/{equip_id}/State | String | RUN/IDLE/STOP/FAULT |
| Equip/{equip_id}/CurrentBody | String | 현재 차량. 없음은 빈 문자열 → DAS MQTT에서는 null |
| Equip/{equip_id}/AlarmCode | String | 알람. 없음은 빈 문자열 → DAS MQTT에서는 null |
| Equip/{equip_id}/Revision | UInt64 | 참고용 순번. DAS는 Snapshot 안 rev를 사용 |
| Line/{zone_id}/State | String | RUN/STOP/BLOCKED |
| Line/{zone_id}/StopReason | String | 정지 사유. 없음은 빈 문자열 |
| Line/{zone_id}/Revision | UInt64 | 구역별 순번 |
| Line/BF/Occupied, Capacity | Int32 | 점유·용량 |
| Cells/{cell}/Kits/{kit}/Stock | Int32 | 키트별 재고. 기존 코어 시험 모드의 음수도 그대로 관측 |
| Cells/{cell}/Kits/{kit}/Revision | UInt64 | 키트별 순번 |
| Factory/SimTime | Double | 가상 경과 초. 선택 점검용, MQTT 발행 없음 |
| Factory/OutCount | UInt64 | 실행별 OUT 출고 수. 선택 점검용, MQTT 발행 없음. 출고는 OUT END 사건으로 전달 |
| Factory/Revision | UInt64 | Factory 관측 묶음 순번 |
| Server/Heartbeat | UInt32 | 실제 경과 초 누적. UInt32 상한에서 순환 |
| Server/PreviewOnly | Boolean | 미리보기=true, Stage3 MQTT 입력 실행=false |

### v2 설비별 수집

```json
{"rev":2,"t":"2026-11-17T14:03:21.500+09:00","state":"RUN","current_body_no":"PV5-261117-0003","alarm_code":null}
```

- 한 서버 안에서 설비별 Snapshot 노드를 각각 구독한다. 여러 설비를 합친 단일 JSON 노드가 아니다.
- 초기 rev=1, 어느 필드든 바뀌면 +1. JSON 전체를 한 번에 갱신하므로 DAS는 한 노드만 읽는다.
- State/CurrentBody/AlarmCode 및 Revision은 탐색·점검용이다. 예전 홀짝 Revision 읽기는 폐기했다. DAS의 상태 수집에는 Snapshot만 사용한다.
- 동일 값이면 rev와 t는 유지한다. 재접속 후 현재 Snapshot을 다시 읽는다. 다른 설비의 rev끼리 비교하지 않는다.
- Snapshot의 t와 SourceTimestamp는 기본적으로 코어 snapshot의 timestamp를 사용한다. 시각은 +09:00으로 제공한다. 공정 배속을 사용하면 미래 시각이 될 수 있으므로 미리보기 배속을 정식 MQTT 시연에 사용하지 않는다.
- heartbeat는 실제 1초 누적이다. SourceTimestamp가 오래됐다는 이유로 단절을 판단하지 않는다.

### S1 합치기와 실제 장비 범위

v2 §4.2 기준으로 DAS가 S1-EQ1/EQ2를 합친다. state·alarm_code는 PLC, current_body_no는 시뮬레이터 Snapshot, source=MC_3E, ts는 두 원천 중 늦은 시각이다. PLC 또는 시뮬레이터가 끊기면 S1-EQ1/EQ2 status도 재전송하지 않는다. 여기의 S1 가상 state는 단독 시험용이며 실제 DAS 합치기에서는 사용하지 않는다.

v2 §7의 실물 STOP/FAULT/무수신에 따른 코어 동결 정책은 [Stage3-2 사용자/PM 합의](../plan/T3-18-stage3-2.md)로 폐기했다. 실물 상태의 수집·운송 판단은 DAS/FMS가 담당하며 가상 설비에 되먹임하지 않는다. 정식 경로와 미리보기 모두 실물 상태를 구독하지 않는다.

DAS의 heartbeat 2초 무변화 시 status와 line status 재전송 중단, OnTrack까지 목표 7초 이내 표시는 DAS/OnTrack 공동 측정 대상이다. 서버는 heartbeat 1초만 제공한다. 실제 측정은 NOT_RUN이다.

### 시험용 사건 문자열 배열

| 노드 | 타입 | 의미 |
|---|---|---|
| Events/RunId | String | 서버 인스턴스마다 새 UUID |
| Events/LastSeq | UInt32 | 마지막 공개 사건 순번. 초기 0, 사건은 1부터 |
| Events/Buffer | String[] | 최근 256개 사건 JSON, 오래된 순서 |

- 코어 BodyRegistered/Step/EquipEvent만 버퍼로 보낸다. EquipStatus/LineStatus는 Snapshot으로 제공한다.
- Buffer를 먼저 갱신하고 LastSeq를 나중에 갱신한다. 읽기 도구는 RunId/LastSeq를 읽기 전후 대조하고, 확인된 LastSeq를 넘는 행은 아직 반영하지 않는다.
- 같은 RunId이면 저장한 seq 다음부터, 새 RunId 또는 저장값 없음이면 남아 있는 버퍼 처음부터 읽는다.
- 버퍼가 잘린 구간은 gap=true로 표시하며 자동 복원하지 않는다. UInt32 순번 상한이면 묵시적으로 순환하지 않고 실패한다.
- msg_id는 UUIDv5(UUID(RunId), str(seq))로 계산한다. 같은 사건의 재읽기에도 ID가 같다.
- Python probe는 읽기·gap 검출만 한다. Node-RED 파일 컨텍스트 설정, MQTT 발행 후 커서 저장, 수신측 중복 제거는 이 코드가 대신 구현하지 않는다.
- 개별 설비 상태 수집 경로는 유지한다. 사건 버퍼만 T3-41의 공통 순번 경로로 분리한다.

```powershell
$env:PYTHONPATH = 'simulators'
.\.venv-opcua\Scripts\python.exe -B -m production.opcua_probe --events
# 위 출력의 run_id와 처리한 마지막 순번으로 재접속 읽기 시험:
.\.venv-opcua\Scripts\python.exe -B -m production.opcua_probe --events --run-id '<출력된 UUID>' --last-seq 3
```

Node-RED의 String[] 지원은 미검증이다. Python OPC UA 클라이언트에서 문자열 배열을 실제로 읽었으며, 연속 ARRIVE/START와 반복 NG, 커서 이어읽기, Buffer 공개 순서, 안정적인 msg_id를 검증했다. 이 결과를 Node-RED 지원 확정으로 보고하지 않는다.

## 의존성 도입 이유

기존 paho-mqtt는 OPC UA 서버·namespace·노드·구독을 제공하지 않으므로 asyncua==2.1.0을 별도 requirements-opcua.txt로 추가했다. 이 연결 시험은 paho 설치 없이 실행한다. 기존 MQTT 의존성은 변경하지 않았다.
검증 환경: Windows, Python 3.14.7, 격리 venv. 팀 표준 Python 3.11에서의 실행은 NOT_RUN이며 호환성 완료로 보고하지 않는다.

## 검증 결과

```powershell
.\.venv-opcua\Scripts\python.exe -B -m unittest discover -s simulators -q
```

- 전체 130개 PASS, 실패/건너뜀 0. 상태·사건 네트워크 테스트 11개 및 순수 사건 모델 테스트 3개 포함.
- namespace 탐색, 설비별 값·타입, 외부 쓰기 거부, FAULT/STOP·차량 번호, Snapshot 구독, 재접속 읽기, 잘못된 상태/범위 거절, 실제 시간 heartbeat 검증. v2 개정 전 홀짝 Revision 시험은 Snapshot 단일 읽기 시험으로 대체했다.
- 별도 실제 소켓 스모크: S2-EQ1=FAULT/JAM, S2-EQ2=STOP, 동일 차량 번호, Revision=2, Heartbeat=1을 클라이언트에서 확인(최초 Stage2 시험).
- preview 실행기 1초 실행·정상 종료 확인.
- 선택 의존성 미설치 환경에서는 네트워크 테스트 11개가 명시적으로 SKIP된다. 위 PASS 결과는 설치된 전용 venv 실행 결과다.
- Node-RED→MQTT, 실제 FMS, PLC/인버터 연동은 NOT_RUN.

## 후속 단계

Stage3에서 MQTT 입력과 OPC UA 출력을 연결하고 생산 MQTT publish 0건을 로컬 브로커로 검증했다. 다음 공동 시험은 Node-RED String[]/파일 컨텍스트 복구, S1 합치기, 실제 FMS/실물 장비와의 전체 경로다.
