# 설비 DAS Import

- `ontrack-das-integrated.json`은 설비 DAS 담당(최승재)만 수정하며, 변경할 때는 PR로 PM 리뷰를 받는다.
- 현장 DAS PC의 `flows.json`은 이 파일을 Import해서만 변경한다. 현장 PC에서 `Install-Flow.ps1`을 실행하는 것은 설비 DAS 담당자만 수행한다.

`ontrack-das-integrated.json`은 기존 생산 OPC UA·PLC·인버터 통합본에 PLC 수동 쓰기 그룹을 추가한 파일이다. [사용 가이드](../../docs/guides/equipment-das.md)를 따른다. 탭은 비활성, PLC 쓰기는 `DAS_PLC_WRITE_ENABLED=false`가 기본값이다. 기존 통합본과 노드 ID를 공유하므로 현재 Flow를 Export한 후 교체한다. 두 수집본을 동시에 켜지 않는다.

통합 범위는 생산 시뮬레이터 OPC UA → DAS → MQTT, 실물 PLC/인버터 → DAS → MQTT다. 시뮬레이터·FMS 코어는 기존 main 구현을 사용한다. 이 브랜치는 공유용 Flow·수동 PLC 시연 쓰기·설치 도구·문서를 추가한다.

| 시연 | 조작과 현재 동작 |
| --- | --- |
| S1 PLC 상태 | PLC STOP/IDLE/RUN/FAULT 버튼 → D3000/D3001 쓰기·재조회 → 기존 읽기 경로로 S1-PLC1 상태 발행·S1-EQ1/2 합치기 |
| 검사 컨베이어 정지 | 설정 주파수 0 Hz → 실물 감속 → 실제 출력 주파수 0에서 Q-CV1 STOP → 서버 모드 화면 정지·기존 생산 코어 Q1~Q3 동결 |
| 검사 컨베이어 복구 | 주파수 설정·운전 지령 → 실제 출력 주파수 상승 시 Q-CV1 RUN → 화면·검사 공정 재개 |
| 시연 종료 | PLC 원복 재조회 성공 확인 후 쓰기 차단. 인버터는 담당자가 승인한 운전 상태로 복구 |

인버터는 실제 출력 주파수로 RUN/STOP을 판정한다. 설정 주파수만 0이 된 시점에 STOP을 앞당기는 변경은 포함하지 않았다. 실물 운전은 차체 점유와 자동 연동하지 않는다. FMS 신규 배정은 작업·가용 셀 등 조건에 따르며 버튼만으로 새 작업이 생성되지 않는다. 실제 동작 확인과 자동 mock 시험 결과를 구분해서 기록한다.

`src/plc-manual.js`가 시연 Function 소스다. JSON 안 `plc-demo-control.func`와 같아야 한다. 기존 읽기 노드·Function은 변경하지 않았다. `fixtures/existing-node-hashes.json`은 기존 탭 외 133개 노드의 변경 여부를 검증한다.

## Flow 설치·업데이트 (Windows PowerShell)

Node-RED를 먼저 정상 종료하고 저장소 루트에서 실행한다. 이 스크립트는 전체 시스템이나 Node-RED를 실행하지 않는다.

```powershell
# 팀원 PC: 패키지/settings를 준비할 전용 DAS 폴더
.\tools\das\Install-Flow.ps1 -UserDir "$env:USERPROFILE\.node-red-ontrack"
```

현재 승재 PC 통합 환경은 다음 명령이다. 실행 중 앱을 종료하는 명령은 자동으로 수행하지 않는다. **PLC 원복을 먼저 완료**한 뒤 로컬 스택을 종료하고 적용한다.

```powershell
.\tools\das\Install-Flow.ps1 -UserDir 'C:\dev\ontrack\local-runtime\node-red' -MqttPort 11883 -OpcUaEndpoint 'opc.tcp://127.0.0.1:14840/ontrack/'
```

- 미리보기는 같은 명령 뒤에 `-WhatIf`를 추가한다. 파일을 만들거나 바꾸지 않는다.
- 실행 중인 대상 Node-RED 또는 편집기 포트 사용이 감지되면 파일을 바꾸지 않고 중단한다. 확인 실패 시에도 중단한다. 기본 편집기 포트는 1882이며 `-EditorPort`로 지정한다.
- 기존 `flows.json`을 `UserDir/flow-backups/`에 복사한 뒤 새 통합 Flow로 교체한다. 전용 DAS 폴더의 flows.json 전체를 교체하므로 다른 개인 Flow와 함께 쓰는 폴더에는 적용하지 않는다. custom flowFile을 쓰던 환경은 가이드의 명시적 실행 명령으로 새 flows.json을 선택한다.
- MQTT 주소·포트는 `-MqttHost`, `-MqttPort`, OPC UA 주소는 `-OpcUaEndpoint`로 지정한다. PLC/인버터 IP·레지스터는 원본 그대로이며 Node-RED에서 별도 확인한다.
- 수집 탭은 활성화하고 PLC 쓰기 환경변수는 **문자열 false**로 설정한다. 매 업데이트 후 쓰기 허용은 사용자가 다시 켠다.
- 기존 settings.js·credentials·context는 유지한다. settings.js가 없을 때만 file 컨텍스트가 포함된 최소 파일을 만든다. 패키지는 §1 가이드대로 미리 설치해야 한다.
- 마지막에 Node-RED 실행 명령과 `http://127.0.0.1:1882`를 출력한다. DB 초기화·서비스 종료·패키지 설치·PLC 쓰기는 수행하지 않는다.
- 잘못 적용한 경우 Node-RED를 끈 상태에서 출력된 백업 파일을 flows.json으로 복사해 복구한다. 컨텍스트·설정·자격증명을 지우지 않는다.

```powershell
.\tools\das\Test-InstallFlow.ps1
```

설치 시험은 `.runtime/` 임시 폴더에서 새 설치·정확한 백업·설정 보존·WhatIf·잘못된 입력·실행 중인 프로세스·사용 중인 포트 차단을 확인한다. 개인 Node-RED와 실물 PLC는 변경하지 않는다.

```powershell
node --test tools/das/test-plc-manual.cjs
```

네이티브 시험은 Node-RED·MC 패키지가 설치된 node_modules 경로를 지정한다. `mqtt`와 `node-red-tienho-mcprotocol@2.0.0`, Node-RED가 필요하다. 현재 PC에는 `C:\mosquitto\mosquitto.exe`가 있어야 한다. 시험 스크립트의 Mosquitto 경로는 다른 PC 환경에 맞춰 지정해야 한다.

```powershell
$env:DAS_NODE_MODULES = 'C:\dev\node-red-opcua-test\node_modules'
$env:DAS_MC_NODE_MODULES = 'C:\dev\ontrack\deliverables\T3-18-DAS\.hardware-deps\node_modules'
node tools/das/integration-plc-manual.cjs
```

시험은 임의의 localhost 포트와 `.runtime/` 임시 userDir을 사용한다. 원래 수집 경로 중 PLC 읽기·변환·MQTT 경로와 추가한 수동 쓰기 경로를 로드한다. OPC UA·인버터·Spring/FMS 종단 시험은 이 스크립트 범위가 아니다. 실제 PLC 주소로는 연결하지 않으며 개인 Node-RED는 변경하지 않는다.
