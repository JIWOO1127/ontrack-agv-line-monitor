// 서버가 만드는 원인·조치 문구 모양 (AgvCommLostNotes, BasicAlertRules, InspectionIdleJudge,
// LineStopMarginCalculator, AgvPositionEtaSource). [code, 원문, 그대로 남아야 하는 값]
export const NOTES = [
  ['COMM_LOST', 'M1-EQ1 신호 없음', ['M1-EQ1']],
  ['COMM_LOST', 'M5 라인 신호 없음', ['M5']],
  ['COMM_LOST', 'AGV-B02 신호 없음 · 서버 마지막 수신 기록 없음', ['AGV-B02']],
  ['AGV_LAST_NODE', '끊기기 직전 위치: 노드 모름 (좌표 x=30.0 y=38.8)', ['x=30.0', 'y=38.8']],
  ['AGV_LAST_NODE', '끊기기 직전 위치: 모름', []],
  ['AGV_NO_TRANSFER', '끊기기 직전 작업: 운반 중 아님 (AGV가 받은 주문 없음)', []],
  [
    'AGV_NO_TRANSFER',
    '끊기기 직전 작업: 운반 중 아님 (마지막 주문 T-000777 노드를 모두 지남)',
    ['T-000777'],
  ],
  [
    'AGV_NO_TRANSFER',
    '끊기기 직전 작업: 운반 중 아님 (마지막 작업 T-000123 COMPLETED)',
    ['T-000123', 'COMPLETED'],
  ],
  [
    'AGV_TASK_UNKNOWN',
    '끊기기 직전 작업: 확인 불가 (주문 T-000999의 FMS 작업 정보 없음 · 남은 노드 모름)',
    ['T-000999'],
  ],
  [
    'AGV_TASK_UNKNOWN',
    '끊기기 직전 작업: 확인 불가 (작업 T-000123이(가) AGV-B03에 배정됨)',
    ['T-000123', 'AGV-B03'],
  ],
  [
    'AGV_TASK_UNKNOWN',
    '끊기기 직전 작업: 진행 여부 확인 불가 (작업 T-000123 · 단계 TO_DROPOFF · 남은 노드 모름 · 작업 차체 모름)',
    ['T-000123', 'TO_DROPOFF'],
  ],
  [
    'AGV_LOAD',
    '끊기기 직전 적재(AGV 보고): 차체 PV5-261116-0003 · 키트 KIT-7',
    ['PV5-261116-0003', 'KIT-7'],
  ],
  ['AGV_LOAD', '끊기기 직전 적재(AGV 보고): 없음', []],
  [
    'FIELD_CHECK',
    '현장 확인 필요: AGV-B01 마지막 위치 모름 · 현장에서 AGV를 찾아 확인 · 운반 작업 진행 여부 확인',
    ['AGV-B01'],
  ],
  ['FIELD_CHECK', '현장 확인 필요: AGV-B01을(를) 노드 D_S2 부근에서 확인 · 적재물 확인', ['D_S2']],
  ['EQUIP_FAULT', 'M1-EQ1 고장 E-102', ['M1-EQ1', 'E-102']],
  ['INV_TRIP', 'Q-CV1 고장', ['Q-CV1']],
  ['LINE_BLOCKED', 'M5 막힘 (작업자 정지)', ['M5', '(작업자 정지)']],
  ['INSPECTION_IDLE', '다음 차 도착까지 약 312초', ['312']],
  [
    'BODY_AGV_SHORTAGE',
    '가장 가까운 쉬는 차체 AGV: AGV-B03 88초 (작업 중 2대, 통신 끊김 1대)',
    ['AGV-B03', '88', '2', '1'],
  ],
  ['BODY_AGV_SHORTAGE', '쉬는 차체 AGV 없음', []],
  // T3-87: 진행 없음 AGV(AgvPositionEtaSource.summary) — 개수와 꼬리 목록
  [
    'BODY_AGV_SHORTAGE',
    '쉬는 차체 AGV 없음 (통신 끊김 1대, 진행 없음 1대) · 진행 없음: AGV-B04(D_WB, 12:34:56부터)',
    ['AGV-B04', 'D_WB', '12:34:56'],
  ],
  [
    'BODY_AGV_SHORTAGE',
    '가장 가까운 쉬는 차체 AGV: AGV-B03 88초 (진행 없음 2대) · 진행 없음: AGV-B04(위치 모름, 12:34:56부터), AGV-B05(D_S2, 01:02:03부터)',
    ['AGV-B03', '88', 'AGV-B04', 'AGV-B05', 'D_S2', '01:02:03'],
  ],
  // T3-87: BF 픽업 담당 AGV(BfPickupEtaSource) — 유효 1대, 유효+무효, 전부 무효 + 쉬는 AGV 요약, 무효 이유 5종
  ['BODY_AGV_SHORTAGE', 'BF 픽업 담당 AGV-B01 40초', ['AGV-B01', '40']],
  [
    'BODY_AGV_SHORTAGE',
    'BF 픽업 담당 AGV-B01 40초 · AGV-B02 ETA 확인 필요(통신 끊김)',
    ['AGV-B01', '40', 'AGV-B02'],
  ],
  [
    'BODY_AGV_SHORTAGE',
    'BF 픽업 담당 AGV-B01 ETA 확인 필요(값 없음), AGV-B02 ETA 확인 필요(35초 전 값) · 쉬는 차체 AGV 없음 (통신 끊김 1대)',
    ['AGV-B01', 'AGV-B02', '35', '1'],
  ],
  [
    'BODY_AGV_SHORTAGE',
    'BF 픽업 담당 AGV-B01 ETA 확인 필요(AGV 상태 모름), AGV-B02 ETA 확인 필요(진행 없음) · 가장 가까운 쉬는 차체 AGV: AGV-B03 88초',
    ['AGV-B01', 'AGV-B02', 'AGV-B03', '88'],
  ],
  [
    'CELL_FAULT',
    'BF 맨 앞 PV5-261116-0004의 목적 셀을 쓸 수 없음: S1(S1-EQ1 FAULT)',
    ['PV5-261116-0004', 'S1(S1-EQ1 FAULT)'],
  ],
  [
    'CELL_FULL',
    'BF 맨 앞 PV5-261116-0004의 목적 셀 S2 작업 중, 남은 41초 (고장: S4(S4-EQ1 COMM_LOST))',
    ['PV5-261116-0004', 'S2', '41', 'S4(S4-EQ1 COMM_LOST)'],
  ],
  ['KIT_SHORTAGE', 'S2 셀 키트 결품', ['S2']],
  ['PRIORITIZE_IDLE_AGV', '유휴 차체 AGV를 BF에 우선 배정', []], // 서버는 더 안 보내지만 예전 경보 이력에 남아 있다(#127)
  ['USE_S4', 'S4(유연 셀) 대체 투입', ['S4']],
  // T3-87(#122): 권할 조치를 지금 실행할 수 없는 이유. S4 두 가지만 화면에 오른다(AGV 우선 배정 안내는 mapAlert 가 거른다). 고장 목록은 식별자·상태라 원문 그대로
  ['ACTION_UNAVAILABLE', 'S4 대체 투입 불가: S4 작업 중, 남은 40초', ['S4', '40']],
  ['ACTION_UNAVAILABLE', 'S4 대체 투입 불가: S4 고장(S4-EQ2 FAULT)', ['S4', 'S4-EQ2 FAULT']],
]
