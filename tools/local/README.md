# 로컬 시험 데이터 초기화 (Windows native stack)

대상: `C:\dev\ontrack\local-runtime\Start-Local.ps1`로 구성한 격리 로컬 스택. Docker·개인 Node-RED·공유 DB용 명령이 아니다. PostgreSQL 127.0.0.1:15433/team3, MQTT 11883(persistence false), Node-RED 1882를 검사한다.

시작부터 셀에 차체가 보이는 것은 백엔드가 DB의 이전 `equipment_state`, `work_order_event`, task 등을 복원하기 때문일 수 있다. 브로커를 계속 켜두면 retained 상태/계획도 남는다. 시뮬레이터 코어와 FMS 실행 메모리를 비우려면 함께 종료해야 한다. DAS 파일 context에는 사건 전송 커서가 남는다.

## 직접 실행

PowerShell에서 다음 순서대로 실행한다. **진행 중인 로컬 시험은 종료되며 이전 계획·차량·실적·작업·경보 기록은 초기화된다.** 로그인 계정, 기준정보, Flow 배선/설정은 보존한다.

```powershell
# 1. 스택 종료. DB는 켜둔다(Stop-Local.ps1은 DB까지 끄므로 여기서는 사용하지 않는다).
node C:\dev\ontrack\local-runtime\stack.cjs stop

# 2. 이 저장소 루트에서 초기화 대상 확인만 하기(선택)
& .\tools\local\Reset-LocalTest.ps1 -RuntimeDir C:\dev\ontrack\local-runtime

# 3. 백업 후 초기화
& .\tools\local\Reset-LocalTest.ps1 -RuntimeDir C:\dev\ontrack\local-runtime -Apply

# 4. 다시 시작
& C:\dev\ontrack\local-runtime\Start-Local.ps1
```

브라우저를 새로고침하고 새 계획 CSV를 업로드·발행한다. 초기화 후에는 계획을 다시 발행하기 전 차량이 없어야 한다. 실물 PLC·인버터의 현재 상태는 DAS가 다시 읽으므로 표시될 수 있다.

DB까지 꺼졌다면 2번 전에 다음으로 DB만 켠다.

```powershell
& 'C:\Program Files\PostgreSQL\18\bin\pg_ctl.exe' -D C:\dev\ontrack\local-runtime\pgdata -l C:\dev\ontrack\local-runtime\postgres.log -o '-h 127.0.0.1 -p 15433' -w start
```

저장소 스크립트를 직접 실행해도 같다.

```powershell
& C:\dev\ontrack\local-main\tools\local\Reset-LocalTest.ps1 -RuntimeDir C:\dev\ontrack\local-runtime -Apply
```

## 삭제 범위·백업

- 비움: 생산 계획/행, 차량/공정/사건, 설비/라인/AGV 상태, FMS 작업/배정/사건, 경보/사건(기본 14개 테이블). V6 equip_event_message가 있으면 그 표도 포함해 총 15개다. 이 표를 남기면 재시작 후 키트 재고가 복원될 수 있다. 한 DB 트랜잭션으로 초기화하며 CASCADE는 쓰지 않는다.
- 보존: users(로그인·비밀번호), Flyway 이력, 기준정보, Node-RED flows/settings/credentials. PLC·인버터에 쓰기 명령을 보내지 않는다.
- DAS `node-red/context`는 삭제 대신 `local-runtime/reset-backups/{시각}/node-red-context`로 옮긴다.
- 초기화 전 전체 DB dump를 같은 백업 폴더에 만든다. DB 백업 실패 시 초기화하지 않는다. 백업에는 계정·시험 정보가 있으므로 Git에 올리지 않는다.
- MQTT는 persistence=false이므로 완전히 종료하면 retained와 세션이 함께 사라진다. 다른 설정의 브로커에서는 실행을 거부한다.
- 앱 포트나 추적 중인 프로세스가 살아 있으면 실행을 거부한다. 다른 PC/컨테이너에서 이 로컬 DB에 연결하는 별도 프로그램도 먼저 종료한다.

이 스크립트는 자동 재시작하지 않는다. 초기화 후 오래된 수동 MQTT 재생기/개인 Node-RED를 같은 브로커에 다시 붙이면 과거 상태를 재발행할 수 있으므로 새 시험용 입력만 사용한다.

## 시험과 배치

```powershell
python -B -m unittest discover -s tools/local -p 'test_*.py' -v
```

PowerShell이 필요하다. 검사에는 임시 폴더만 사용하며 실행 거부와 V6 유무별 초기화 계획을 검증한다. 실제 DB 데이터를 삭제하지 않는다. Reset-LocalTest.ps1과 Reset-Plan.ps1은 같은 폴더에 함께 둔다. 기존 PC의 Reset-Local.ps1 단축 wrapper를 쓰려면 이 두 파일을 local-runtime에 복사하고 wrapper가 해당 사본을 호출하도록 구성할 수 있다. 이 저장소는 로컬 DB/Node-RED 전체 설치나 개인 Start-Local.ps1을 자동 생성하지 않는다.

검증(2026-11-18): PowerShell 문법 및 실제 로컬 DB 읽기 전용 미리보기 통과. 잘못된 runtime/브로커/도구 실행 거부, V6/기존 스키마 대상 계산 시험 **7개 PASS**. 실제 초기화(-Apply)·복원은 실행하지 않았다. 실제 복원 시험 없이 데이터 복구 완료를 보장하지 않는다.
