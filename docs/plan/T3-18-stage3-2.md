# T3-18 Stage3-2 — 가상 설비와 실물 설비의 역할 분리

작성: 2026-11-17. 브랜치: feat/T3-18-production-sim.
사용자·PM 최신 합의가 이전 T3-41 v2.1 §7과 Stage3의 실물→코어 정지 정책을 대체한다.

## 확정 역할

생산 시뮬레이터는 실제 설비라고 가정한 가상 설비의 작업·상태를 재현한다. 계획에 따라 차량을 등록하고 FMS의 픽업·배송 결과로 위치를 반영하며 공정 사건과 설비 상태를 OPC UA로 제공한다. 목적지 선택, 배차, 대기·취소·재배정 판단은 FMS 책임이다. 실물 PLC·인버터 상태는 시뮬레이터 입력이 아니다.

- 입력: plan/released, fms/task만 MQTT 구독.
- 출력: 설비별 Snapshot과 공정 사건 버퍼를 OPC UA로 제공. DAS가 MQTT로 변환.
- 실물 PLC/인버터 → DAS → MQTT → FMS/OnTrack. 생산 시뮬레이터로 돌아오는 제어 경로 없음.
- FMS가 운송 결과를 주기 전 BF/셀에서 임의로 차량을 옮기거나 다른 셀을 선택하지 않는다.
- 가상 설비 자신의 cycle/점유/재고/판정/시험 고장은 설비 동작 모델로 유지한다. 실물 STOP/FAULT/무수신으로 가상 타이머를 바꾸지 않는다.
- S1-PLC1/Q-CV1 가짜 OPC UA 노드를 추가하지 않는다. S1-EQ1/EQ2 가상 Snapshot은 계속 제공한다. DAS의 실물 필드 합치기는 DAS 책임이며 가상 코어로 피드백하지 않는다.

## 변경 범위와 순서

1. 역할 경계 회귀 테스트: 실물 구독 없음, 실물 상태를 넣어도 가상 진행 불변, FMS 결과 전 대기/지정 셀 도착 확인.
2. node/factory/runtime/CLI에서 실물 상태 처리, 신선도 시계, 최초 수신 대기, standalone 옵션 제거.
3. 실제 로컬 MQTT/OPC UA 시험을 FMS→가상 S1 진행 및 외부 실물 상태 비간섭 시나리오로 변경.
4. README/노드 안내/이전 계획에 최신 결정 표시. PM 소유 DAS 문서·flows.json과 FMS 코드는 변경하지 않음.
5. 전체 테스트 후 stage3-2 커밋·T3-18 브랜치 푸시.

기존 test_equipment_input의 실물 동결·복구 테스트는 폐기된 요구사항 검증이므로 역할 분리 회귀 테스트로 교체한다. 기존 가상 고장/복구 테스트는 유지한다.

## 검증

환경: Windows, Python 3.14.7 venv, asyncua 2.1.0, paho-mqtt 2.2.0, 로컬 Mosquitto 2.1.2.

```powershell
$env:PYTHONPATH = 'simulators'
$env:MOSQUITTO_EXE = 'C:\mosquitto\mosquitto.exe'
.\.venv-opcua\Scripts\python.exe -B -m unittest discover -s simulators -q
```

- 전체 154개 PASS, 실패/건너뜀 0 (29.847초).
- 새 역할 경계 4개: 입력 토픽 두 개만 구독, 실물 RUN/IDLE/STOP/FAULT 및 잘못된 외부 메시지가 가상 S1/검사 출력에 영향 없음, 실물 없이 S1/검사 완료, FMS 결과 전 BF/운송/셀 대기 및 FMS 지정 S4 도착.
- CLI: 기본 실행에 실물 대기 없음, 폐기된 --standalone 옵션 거절.
- 실제 로컬 소켓: MQTT 계획→OPC UA BF 사건→시험용 FMS 픽업/배송→가상 S1 Snapshot→별도 시험 클라이언트의 PLC STOP/인버터 FAULT 발행 후에도 S1 END/IDLE 출력. MQTT 구독 두 개와 생산 직접 MQTT 출력 0건 확인.
- 기존 가상 고장·복구, 판정, 재고, FMS 중복·잘못된 배송 입력, OPC UA Snapshot/사건 읽기 및 AGV 테스트 유지.
- 폐기된 실물 동결 테스트 9개를 새 역할 경계 테스트 4개로 교체해 이전 159개에서 154개가 됐다. 실제 장비는 연결하지 않았으며 FMS/실물 상태 입력은 시험 클라이언트가 모사했다.
- 팀 표준 Python 3.11/Mosquitto 2.0.22와 실제 Node-RED/FMS/PLC/인버터 공동 시험은 NOT_RUN.

## 팀 전달 사항

- FMS는 DAS가 내는 실물 상태를 보고 운송 정책을 결정한다. 생산 시뮬레이터에는 기존 fms/task 픽업·배송 결과만 전달한다. 새 설비 운전 명령 프로토콜은 추가하지 않는다.
- 실물 STOP/FAULT에도 가상 공정 사건은 계속 나올 수 있다. 이는 실물과 가상 설비의 분리 모델이다. FMS는 실물 운전 가능 여부와 가상 STEP 완료를 구분해서 판단해야 한다.
- T3-41 §7의 실물→생산 코어 동결 표는 최신 합의와 달라 PM 문서에서 갱신해야 한다. S1 필드 합치기는 가상 공정 타이머를 제어하지 않는다.
- 실제 팀 FMS/Node-RED/PLC/인버터 공동 시험과 화면 지연 측정은 NOT_RUN.
