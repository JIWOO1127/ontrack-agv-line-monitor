# T3-18 AGV instantActions — T3-43 FMS 연동 안내

작성 2026-11-17. 시뮬레이터 구현 기준이며 FMS 적용과 공동 연동 검증은 별도다.
근거: VDA 5050 2.1.0 §6.6.3, §6.8, §6.11.
https://github.com/VDA5050/VDA5050/blob/2.1.0/VDA5050_EN.md

## 요청과 결과

토픽: `uagv/v2/ontrack/{agv_id}/instantActions`.
정상 VDA header와 아래 actions를 보내며 actionId는 로봇 프로세스 수명 동안 재사용하지 않는다.

```json
{"headerId":1,"timestamp":"2026-11-17T00:00:00.00Z","version":"2.1.0","manufacturer":"ontrack","serialNumber":"AGV-B01","actions":[{"actionId":"cancel-unique-1","actionType":"cancelOrder","blockingType":"HARD"}]}
```

결과는 해당 로봇 state.actionStates의 actionId로 찾는다.

```json
{"actionId":"cancel-unique-1","actionType":"cancelOrder","actionStatus":"FINISHED"}
```

- startPause: paused=true, 주행/취급 동결, FINISHED.
- stopPause: paused=false, 실행 재개, FINISHED.
- 중요 변경: 기존 시뮬레이터는 두 이름이 반대로 구현돼 있었다. VDA 2.1의 startPause=정지, stopPause=재개로 수정했으므로 FMS도 이 의미를 사용한다.
- cancelOrder: 노드 위 또는 상하차 정차 중이면 즉시 취소. 간선 이동 중이면 RUNNING을 보고하고 다음 노드에서 멈춘 뒤 FINISHED를 보고한다. 그 노드가 적재/하역 노드여도 취급을 새로 시작하지 않는다.
- 간선 중간에서 pause된 상태의 cancel은 RUNNING으로 대기한다. stopPause로 재개해야 다음 노드에 도착해 취소 완료된다. 배터리 0 등으로 진행할 수 없으면 FINISHED를 임의 생성하지 않는다. FMS는 타임아웃 시 취소 불명 상태로 두고 재배정하지 않는다.
- 수행 중 주문이 없거나 이전 주문이 완료/취소된 경우 새로운 cancel actionId는 FAILED + noOrderToCancel WARNING과 actionId errorReference를 보고한다.
- 미지원 actionType/매개변수는 FAILED. actionId 누락·타입 오류는 validationError이며 로봇 상태를 바꾸지 않는다. 다른 serialNumber 요청은 무시한다.
- 같은 actionId/동일 내용은 기존 결과를 다시 보고하며 재실행하지 않는다. 같은 ID의 다른 내용은 validationError로 거절하고 기존 결과를 유지한다.
- 결과는 즉시 state와 이후 주기 state에 포함한다. 새 order 수락 시 이전 표시 목록을 비우지만 ID 처리 이력은 메모리에 유지해 지연된 취소가 새 order를 취소하지 않게 한다. 새 order가 수락되기 전 FMS가 ACK를 확인해야 한다.
- 이력은 현재 프로세스 수명에 한정된다. 재시작을 새 로봇 세션으로 취급하고 과거 취소 명령을 자동 재전송하지 않는다. 장기 운용용 이력 보존/정리 정책은 미구현이다.

## 취소 완료와 재배정 조건

FMS는 송신 시점 이후의 해당 로봇 State에서 다음을 함께 확인한다.

1. 요청 actionId와 actionType=cancelOrder가 일치하며 actionStatus=FINISHED.
2. orderId가 취소 대상과 일치(orderUpdateId=0은 현재 프로파일 고정).
3. driving=false, nodeStates=[], edgeStates=[].
4. lastNodeId와 위치는 취소가 끝난 실제 노드다. 새 order는 이 노드에서 시작한다.
5. loads를 확인한다. 빈 경우에만 기존 작업의 실제 픽업·하역 상태와 생산 코어를 대조한 후 다른 AGV 재배정을 결정한다. 적재물이 있으면 자동 재배정 금지: 기존 AGV의 후속 운송/복구 정책이 필요하다.

orderId=''를 완료 조건으로 쓰지 않는다. 취소 후 orderId와 lastNodeSequenceId를 보존한다. 취소는 생산 코어의 픽업/배송 완료를 의미하지 않고 화물을 삭제하지도 않는다.

## FMS에서 함께 수정할 부분

- 취소 대기 중 task를 취소/재배정 처리 흐름에 유지하고 로봇을 먼저 해제하지 않는다.
- cancel ACK 처리를 일반 TaskBoard.onAgvProgress의 배송 완료 추정보다 먼저 적용한다. 취소가 목적 노드에서 끝나도 COMPLETED 배송으로 바꾸지 않는다.
- 현재 VdaParser는 모든 actionStates가 FINISHED인지로 orderFinished를 판정한다. FAILED도 terminal이지만 배송 성공과 동일하지 않다. instant action 결과와 order 작업 완료 판정을 분리해야 한다.
- 요청한 actionId만으로 ACK를 연관시킨다. 과거 다른 액션의 FINISHED나 단순 driving=false로 취소 성공을 판단하지 않는다.
- 상태 QoS0 손실 시 동일 actionId·같은 내용으로 재요청 가능. 새 ID로 자동 재시도하지 않는다.

## 검증

전체 simulators unittest 112개 PASS. 신규 12개는 pause/resume ACK, 다음 노드 취소, ID 보존, 새 order 전 취소 장벽, 적재/하역 중 취소, 중복·지연 취소, 미지원/잘못된 입력, 다른 로봇, 무주문 취소, pause 중 취소를 검사한다.
실제 브로커·실제 FMS와의 T3-43 통합 시험: NOT_RUN. 담당자에게 이 문서를 공유하고 정상 취소·중복 취소·적재 취소·취소 타임아웃을 공동 확인한다.
