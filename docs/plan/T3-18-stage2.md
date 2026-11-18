# T3-18 / T3-28 다음 단계 준비

이 문서는 Stage2 당시 결과다. 현재 정식 실행과 실물/가상 역할 분리는 [Stage3-2](T3-18-stage3-2.md)를 따른다. 아래 실물→코어 입력 계획은 최신 합의로 폐기했다.
DAS 계약: [T3-41 v2.1 §4.2·§7](https://github.com/sfaas3-team3/sfaas3-team3/blob/8cf626e/docs/design/das-mapping.md) (별도 docs/T3-41-das-mapping 브랜치, PR #52).

## 구현

- Factory.observation_snapshot(): 설비별 상태, 구역별 상태, 셀·키트별 재고, OUT 출고 수, 가상 시각을 독립 복사본으로 제공한다.
- drain()을 호출하지 않는다. 입력·tick과 같은 직렬화 경계에서 읽는다. 외부 NodeId/MQTT 계약이 아닌 내부 관측 모델이다.
- 전체 기준정보 설비를 포함한다. 실물 설비의 가상 출력 허용을 의미하지 않는다. 발행 원천 필터는 출력 어댑터에서 적용한다.

## 남은 결정

- 셀 총 시간 하나, EQ1/EQ2는 status만: 사용자 확정 완료.
- BF 만차: 현재 M5 BLOCKED. 메인 전체 전파 범위와 재개 조건을 확정한다.
- 키트 0: 현재 일반 모드는 음수 허용, enforce_stock은 대기. 정식 데모 기본 모드를 정한다.
- S1 PLC/조립 후 검사 이송 컨베이어 인버터(Q-CV1): v2 §4.2·§7의 필드 소유권과 정지/복구 표를 기준으로 후속 MQTT 입력을 구현한다. 현재 미리보기에는 실물 입력 없음.
- T3-41 v2(3f38d37)를 반영한다. Node-RED String[] 지원, 영속 커서, 단절 목표 시간은 공동 시험으로 확정한다.
- NG 코드는 codes.json 대조가 필요하다. FMS 목적지·중복 입력은 방어 로직 검증 항목이며 사용자 정책 결정 사항이 아니다.

## stage2 상태 노드 연결 시험 완료

- asyncua==2.1.0을 격리 venv에 설치했다. 별도 requirements-opcua.txt로 관리한다.
- production/opcua_state.py: 설비별 읽기 전용 OPC UA 상태·라인·재고 노드, 설비별 Snapshot(JSON)+rev와 실제 시간 heartbeat.
- production/opcua_preview.py: 시험 계획/가짜 AGV로 상태를 제공하는 실행기. MQTT 미사용, 실제 장비 미사용, 시험용 사건 배열 제공.
- production/opcua_probe.py: namespace URI로 찾고 설비별 Snapshot 하나를 읽는 도구. 사건 RunId/순번으로 이어읽기와 gap 검출도 지원한다.
- 실행법·NodeId·제한: ../design/opcua-state-preview.md.
- T3-41 미확정 사항과 독립적인 연결 시험이다. 기존 --output opcua가 동작하는 전체 생산 경로는 아직 아니다.

검증: Python 3.14.7 전용 venv에서 simulators 123개 PASS(건너뜀 0). 신규 OPC UA 테스트 6개 실패를 먼저 확인한 뒤 구현했고 일관성 probe 테스트 1개를 추가했다. 실제 소켓에서 FAULT/STOP을 읽는 스모크와 실행기 정상 종료도 PASS.
Node-RED/FMS/실물 PLC·인버터 연결 및 팀 Python 3.11: NOT_RUN.
사용자 요청에 따라 Stage2 변경을 feat/T3-18-production-sim에 커밋·push한다. T3-28 PR 게시 시 코어 snapshot과 출력 어댑터 변경의 의존 관계를 정리한다.


## T3-41 v2 반영

- Equip/Line Snapshot 단일 문자열 JSON, 초기 rev=1/필드 변경마다 +1. 필드별 노드는 점검용으로 유지한다.
- Snapshot t와 SourceTimestamp 기본값을 코어의 시간대 포함 timestamp에 맞췄다.
- 시험 버퍼 RunId/LastSeq/Buffer(String[]) 추가. Buffer 후 LastSeq 공개, 최근 256개 제한, gap 검출, UUIDv5 식별 규칙을 구현했다.
- preview는 가짜 AGV를 사용하며 사건 배열도 제공한다. 기존 --output opcua 전체 생산 경로는 아직 미완성이다.
- Python 클라이언트의 실제 OPC UA 네트워크 읽기 시험: 전체 130개 PASS(건너뜀 0). v2 실패 시험을 먼저 확인한 뒤 수정했다.
- Node-RED 파일 컨텍스트, S1 PLC 필드 합치기, 실물→코어 MQTT 입력, DAS 2초/화면 7초 측정은 미실행이다. PM이 담당하는 DAS 설정을 대신 수정하지 않았다.
