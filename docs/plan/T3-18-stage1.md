# T3-18 생산 코어 1단계 구현 기록

작성: 2026-11-17. 담당: 최승재. 브랜치: feat/T3-18-production-sim.
기반: origin/feat/T3-18-production-sim ab3afed. 별도 작업 폴더에서 기존 공유 브랜치를 보존한다.

## 범위 및 결과

- 기존 생산·AGV 91개 기준 테스트 통과.
- 메인라인 전체 고장 정지/복구 구현. 공정 시간, 투입 택트, 신규 등록, READY 차량 이송 동결. 셀·검사 및 BF 픽업은 독립 진행.
- 설비별 FAULT/STOP/IDLE 구분과 완료·결품 대기 차량 번호 보존.
- 임시 MQTT 출력 status retained=true/event=false 반영.
- 네 사양 전체 출고와 NG 포함 도메인 사건·재고·시각 재현 시험 추가.
- 고장 동결·점유 시험 실패(5 failures/1 error), MQTT retained 시험 실패(2 failures)를 먼저 확인하고 기능을 수정했다.

## 검증

명령: `C:/miniconda3/python.exe -B -m unittest discover -s simulators -q`
결과: 100개 PASS. `git diff --check` 확인.
실제 FMS·Mosquitto·OPC UA·Node-RED: NOT_RUN.

## 후속 단계

- 사용자 확정: 조립은 셀 전체 사이클 타임만 계산하고 EQ1/EQ2는 설비별 status만 제공한다. 개별 시간 배분·순차 실행은 불필요하며 보류 과제가 아니다.
- T3-41 docs/design/das-mapping.md는 합의용 초안. 메인 설비 상태도 내자는 D1 제안이 기존 인터페이스 문구와 달라 출력 allowlist를 이번에 축소하지 않음.
- S1 실물 PLC/검사 인버터 입력·원천 선택, 사건 버퍼·설비별 OPC UA 노드, Node-RED 수집 경로는 후속 T3-28 계약/구현 대상.
- BF 만차의 메인 전체 막힘 전파와 작업자 정지 입력은 정책 미확정. 기존 M5 BLOCKED 유지.
- 재고 음수 허용 시험 모드, 셀 판정 코드 매핑, FMS 목적지/멱등 입력 검증은 추가 확인 필요.
- T3-18/T3-28 전체 완료가 아니다. 사용자 요청에 따라 이 1단계 변경을 feat/T3-18-production-sim에 커밋·push한다. PR 병합과 이슈 종료는 별도다.
