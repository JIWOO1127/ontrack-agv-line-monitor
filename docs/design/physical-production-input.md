# 실물 상태 → 생산 공정 동결·복구

2026-11-18 서지우 PM 확정 DM 및 PR #52 das-mapping.md §7 기준. 기존 Stage3-2의 "실물 입력으로 공정을 정지시키지 않는다" 합의를 이 범위에서 교체한다. FMS의 배차·S4 선택·재배정 책임은 유지한다.

## 입력·영향 범위

| MQTT 입력 | 동결할 가상 구역 | 다른 구역 |
|---|---|---|
| ontrack/v1/equip/S1-PLC1/status | S1 | 독립 진행 |
| ontrack/v1/equip/Q-CV1/status | Q1~Q3 | 독립 진행 |

- STOP/FAULT: 해당 구역의 PROCESSING 잔여 시간을 동결하며 종료 판정을 내지 않는다. 해당 검사 구역에서 작업이 끝난 차체도 자동 다음 공정 진행을 대기한다.
- 동결 중 새 차체가 도착하면 ARRIVE 후 WAIT_EQUIPMENT로 기다린다. START·키트 소비를 만들지 않는다.
- 유효 status를 한 번 받은 뒤 실제 경과 5초 이상 미수신: 해당 구역만 동결.
- 한 번도 받은 적 없음: 실물 없는 시험을 위해 정상 진행.
- RUN: 진행 중 작업은 잔여 시간부터 재개한다. 대기 차체는 다음 tick에서 시작한다. S1의 IDLE도 정상 진행이다.
- 현재 Q-CV1 매핑은 RUN/STOP/FAULT다. IDLE 등 미지원 값은 거부하며 이전 유효 수신 시각을 갱신하지 않는다.

Factory는 실물 source별 동결 bool만 받아 순수 가상 시간을 처리한다. 메시지 유효성·실제 경과 5초는 ProductionNode가 입력받은 dt_wall로 계산하며 작업 시간 dt_sim/배속과 분리한다. 큰 tick도 5초 경계에서 나눠 처리한다. 코어에 네트워크·wall-clock I/O를 추가하지 않았다.

## 유효 메시지

```json
{"msg_id":"plc-status-1","ts":"2026-11-18T18:50:00+09:00","equip_id":"S1-PLC1","state":"STOP","alarm_code":null}
```

topic과 equip_id가 일치하고 msg_id 문자열, timezone이 있는 ISO ts, 지원 state가 있어야 한다. 잘못된 입력은 ignored/로그에 사유를 남기며 상태·마지막 유효 수신 시각을 바꾸지 않는다. timeout은 ts의 과거/미래 값이 아닌 수신 경과 기준이다. 기존 계약대로 retained status도 수신하며, 최신 유효 RUN이 계속 들어오지 않으면 5초 뒤 동결한다.

## 출력과 책임

- S1-PLC1/Q-CV1 가짜 Snapshot·status·FAULT/RECOVER 사건을 다시 만들지 않는다. #69 정책 유지.
- 해당 가상 설비 Snapshot은 STOP과 현재 차체 번호를 보고하며 RUN 복구 시 기존 계산 상태로 돌아간다. S1 최종 PLC 필드 합치기는 DAS 책임이다.
- Node-RED Flow와 FMS 코드는 수정하지 않는다. 시뮬레이터는 목적 셀·경로·새 작업을 선택하지 않는다.
- 정지 시 생산 계획이나 전체 공장 시간을 초기화하지 않는다. 가상 설비 자체 고장과 실물 동결 조건은 함께 적용하며 실물 RUN으로 가상 고장이 사라지지 않는다.
- 임시 MQTT 출력 모드도 같은 두 입력을 사용하되 실물 ID의 가상 발행은 금지한다.

별도 CLI 활성화 옵션은 없다. 최신 코드로 생산 시뮬레이터를 재시작해야 구독이 늘어난다. 실제 장비를 직접 읽거나 쓰는 연결은 DAS 담당이다.

## 검증

신규 동결 시험은 구현 전 6개 실패를 확인했다. S1/검사 독립, 잔여 시간 복구, 미수신 정상, 5초 경계·배속 분리, 잘못된 입력, 대기 중 키트 소비 금지, 가짜 실물 출력 금지를 검사한다. 기존 "실물 상태를 무시한다" 시험은 확정 정책에 맞춰 "잘못된 상태만 무시"와 실제 STOP→RUN 검증으로 교체했다.

실제 MQTT→OPC UA 시험은 임시 로컬 브로커/서버에서 유효 PLC STOP 후 S1 잔여 시간 불변·STOP Snapshot, 인버터 FAULT 후 Q1 STOP, PLC RUN 후 S1 END를 확인한다. 실제 PLC·인버터·현장 DAS·FMS 공동 시연은 별도다.

최종 검증: `python -B -m unittest discover -s simulators -q` **169개 PASS, 30.606초**, 실패·건너뜀 0. `git diff --check` 통과. 실제 실물 주소로 요청하거나 장비에 쓰는 동작은 수행하지 않았다.
