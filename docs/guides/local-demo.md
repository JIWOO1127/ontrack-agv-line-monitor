# 로컬 데모 실행·NG 시연

2026-11-18. 이 문서는 **이미 구성된 승재 PC의 격리 native 스택**과 다른 팀원 PC의 일반 실행 명령을 구분한다. 저장소 clone만으로 승재 PC의 설치 경로·실행 도우미가 만들어지지 않는다. 새 PC의 기본 준비는 [실행 가이드](../GUIDE.md)를 따른다.

## 승재 PC: 전체 실행

```powershell
& C:\dev\ontrack\local-runtime\Start-Local.ps1
```

NG 시연(기존 앱이 실행 중이면 종료 후 실행). DB를 비우는 명령이 아니다.

```powershell
node C:\dev\ontrack\local-runtime\stack.cjs stop
& C:\dev\ontrack\local-runtime\Start-Local.ps1 -NgRate 0.05 -Seed 42
```

NgRate 기본값은 0이다. 실행 중 생산 프로세스의 옵션을 바꾸려면 stop 후 재시작해야 한다. 문서화 과정에서는 실행 중 앱을 종료하거나 재시작하지 않았다.

| 구성 | 주소 | 설명 |
|---|---|---|
| 화면 | http://127.0.0.1:5173 | 서버 모드 |
| Spring | http://127.0.0.1:8080 | 기존 로컬 JAR |
| 통합 Node-RED | http://127.0.0.1:1882 | local-runtime/node-red, 생산·PLC·인버터 통합 Flow |
| MQTT | 127.0.0.1:11883 | 로컬 전용, persistence=false |
| 생산 OPC UA | opc.tcp://127.0.0.1:14840/ontrack/ | 생산 --output opcua |
| DB | 127.0.0.1:15433/team3 | 별도 pgdata |

실행 도우미가 사용하는 소스는 local-main, Java는 이미 빌드된 JAR이다. PR 생성만으로 최신 코드가 자동 배치되지 않는다. 승인된 코드를 checkout하고 Java 변경이 있으면 가이드대로 재빌드해야 한다. 개인 로그인 파일·DB 덤프·Flow 자격증명은 공유하지 않는다.

## Node-RED 창이 다르게 보일 때

`node-red`만 실행하면 기본 사용자 폴더를 사용하므로 기존 시험 Flow가 보이지 않을 수 있다.

| 용도 | userDir | 편집기 | OPC UA |
|---|---|---|---|
| 개인 시험 | C:\dev\node-red-opcua-test | localhost:1881로 실행 | 기본 4840 |
| 통합 데모 | C:\dev\ontrack\local-runtime\node-red | localhost:1882 | 14840 |

통합 도우미가 이미 Node-RED를 켰다면 추가 실행하지 않고 1882를 연다. 단독으로 통합 Node-RED만 켜려면:

```powershell
node-red --userDir C:\dev\ontrack\local-runtime\node-red --port 1882
```

이 명령은 MQTT·생산 OPC UA 서버를 함께 켜지 않는다. Invalid endpoint일 때 먼저 OPC UA 서버와 연결 주소의 포트가 같은지 확인한다. 개인 4840 Flow는 데모 14840 서버에 자동 연결되지 않는다. [DAS 설정·PLC D200/D3000·Debug 안내](equipment-das.md)를 따른다.

## 다른 PC: 생산·AGV 수동 실행

MQTT·DAS·Spring·화면은 각자의 기존 설치/설정으로 켠다. 다음은 기본 MQTT 1883/OPC UA 4840 예시다. 브로커가 다른 PC에 있으면 주소를 맞춘다. 터미널 두 개를 사용한다.

```powershell
cd simulators
python -m production --output opcua --host 127.0.0.1 --port 1883 --opcua-endpoint opc.tcp://127.0.0.1:4840/ontrack/ --ng-rate 0.05 --seed 42
```

```powershell
cd simulators
python -m agv --host 127.0.0.1 --port 1883
```

현재 FMS의 액션 없는 주문은 AGV 기본 auto 모드로 받는다. 명시적 HARD pick/drop 주문을 사용하는 FMS는 --handling-mode explicit을 지정한다. NG 시연 변경을 위해 기존 실행과 새 생산 서버를 중복 기동하지 않는다.

## 단방향 순환로 지도로 시연 (T3-109, 11/22)

교통 제어를 켠 시연은 새 지도 `docs/design/master-data-loop/`로 한다(ADR-0023). 옛 지도에서 교통을 켜면 차체 셀 통로에서 교착이 날 수 있다(11/21 리허설).

**T3-115(11/23)부터 이 구성이 기본값이다.** 옵션 없이 띄우면 백엔드·FMS·생산·AGV 시뮬레이터가 모두 `master-data-loop`를 읽고, FMS는 교차로 점유·배차 기록 Redis 보관·2구간 선행 대기가 켜진 채로 뜬다. AGV 시뮬레이터 기본 취급은 `explicit`이다. 아래 표의 옵션은 기본값과 같으므로 생략해도 된다.

| 끄거나 옛 지도로 돌릴 때 | 환경 변수·옵션 |
| --- | --- |
| 교차로 점유 끔 | `FMS_TRAFFIC_ENABLED=false` |
| 배차 기록 보관 끔 | `FMS_JOURNAL_ENABLED=false` |
| 2구간 선행 대기 끔 | `FMS_PRESTAGE_ENABLED=false` |
| 옛 지도 | 백엔드 `MASTER_DATA_DIR=../docs/design/master-data`, FMS `--fms.master-data-dir=...`, 시뮬레이터 `--master-data <저장소>/docs/design/master-data`, 그리고 반드시 `FMS_TRAFFIC_ENABLED=false` |

**시작 전 정리**

- 옛 지도로 떠 있던 생산·AGV 시뮬레이터와 FMS를 모두 끈다. 옛 노드 ID 메시지가 섞이면 위치 불일치가 난다.
- 새 DB를 쓰거나 위 "이전 기록 초기화"를 한다. Redis FMS 저널을 비운다.
- 브로커에 남은(retained) 설비·AGV 상태를 지운다. 남아 있으면 백엔드 시작 직후 통신 끊김 경보가 무더기로 뜬다.

**네 프로그램이 같은 폴더를 보게 한다** (`<저장소>`는 checkout 경로)

| 프로그램 | 지정 방법 |
| --- | --- |
| 백엔드 | 환경 변수 `MASTER_DATA_DIR=<저장소>/docs/design/master-data-loop` (메모리 모드, `MASTER_DATA_LOAD_TO_DB=false`) |
| FMS | `--fms.master-data-dir=<저장소>/docs/design/master-data-loop --fms.traffic.enabled=true --fms.journal.enabled=true` |
| 생산 시뮬레이터 | `python -m production ... --master-data <저장소>/docs/design/master-data-loop` |
| AGV 시뮬레이터 | `python -m agv ... --master-data <저장소>/docs/design/master-data-loop --handling-mode explicit` |

**시작 순서:** 백엔드 → 계획 업로드·발행 → FMS → 시뮬레이터.

- FMS만 따로 재시작하지 않는다(T3-89: 끝난 작업이 늦게 온 메시지로 다시 PLANNED로 보일 수 있음). 다시 할 때는 전부 내리고 이 순서로 올린다.

**확인할 것**

- 3D에 차선 방향 화살표가 보이고, AGV가 겹치거나 역주행하지 않는다.
- 교차로 점유 대기는 "점유 대기 (자동 처리)"로 뜬다. 셀 진입 교차로와 부품 키팅대 입구 INT-01에서 볼 수 있다.
- 교착 의심(DEADLOCK_SUSPECTED)은 뜨지 않아야 한다. 뜨면 시각·AGV·노드를 기록한다.

**되돌리기:** 네 프로그램의 폴더를 `docs/design/master-data`로 돌리고 FMS를 `--fms.traffic.enabled=false`로 다시 띄운다.

## NG 5%의 의미

- S1~S4 셀과 Q1~Q3 검사의 **각 판정**에 같은 확률을 쓴다. 메인라인은 NG 판정 대상이 아니다.
- NG이면 같은 공정의 START→END를 반복하며 성공 전까지 재작업한다. 재작업 시 키트는 추가 소비하지 않는다.
- 판정당 NG 5%는 완성차 직행률 95%를 보장하지 않는다. 조립 1회+검사 3회 경로의 최초 통과 확률은 0.95^4≈81.45%다. 작은 표본에서는 NG 자체가 안 나올 수도 있다.
- 같은 seed뿐 아니라 입력·공정 순서까지 같아야 같은 결과를 비교할 수 있다. 화면에 표시하는 직행률 목표 95%와 실제 측정값을 구분한다.

격리 코어 dry-run에서 CARGO 10대, seed=42/ng_rate=0.05로 10/10 출고와 NG STEP END 5건, 동일 입력 두 번의 공정 결과 일치를 확인했다. 실제 FMS/DAS/화면 전체 시연의 완료 결과는 아니다.

## 이전 기록 초기화

**실물 없이 시연할 때:** 생산과 실물 수집을 종료한 뒤 S1-PLC1/Q-CV1 status의 retained를 정리하거나 개인 비영속 브로커를 재시작하고 생산을 다시 켠다. 과거 상태를 한 번이라도 받은 기존 생산 프로세스도 재시작해야 한다. 영속 브로커는 재시작만으로 retained가 지워지지 않는다. 이미 받은 상태를 방치하면 #95의 5초 단절 판정으로 S1·검사가 계속 동결될 수 있다. 공유 브로커의 상태를 임의로 지우거나 재시작하지 않는다.

현재 상태/차체/키트 재고는 DB 사건에서 재시작 복원될 수 있다. 앱 전체 종료 → 백업·초기화 → 재시작 → 화면 새로고침 → 새 계획 업로드/발행 순서다. [PR #93의 로컬 초기화 안내](https://github.com/sfaas3-team3/sfaas3-team3/blob/feat/T3-18-local-test-tools/tools/local/README.md)를 따른다. 계정·기준정보·Node-RED 배선은 보존한다. V6 equip_event_message도 함께 비워야 이전 키트 재고가 복구되지 않는다.

`--supply`는 실제 공급 수량을 더하므로 max_stock을 넘을 수 있다. 화면은 수신한 stock 그대로 보여준다. KIT_SUPPLY 완료 수신 [PR #91](https://github.com/sfaas3-team3/sfaas3-team3/pull/91)은 main 반영됐다. AGV KIT 지원 [PR #92](https://github.com/sfaas3-team3/sfaas3-team3/pull/92)은 별도 PR이므로 머지 여부를 확인한다.
