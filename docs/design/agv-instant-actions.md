# T3-18 AGV instantActions — T3-43 FMS 연동 안내

작성 2026-11-17, 갱신 2026-11-18. 시뮬레이터 구현 기준이며 FMS 적용과 공동 연동 검증은 별도다. 신규 base/horizon·pick/drop·통신 복귀는 [실행 계약](agv-order-execution.md)을 함께 따른다.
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

통신이 연결된 AGV의 취소 확인과 복귀 AGV의 재사용을 결정할 때 FMS는 송신 시점 이후의 해당 로봇 State에서 다음을 함께 확인한다. 통신 단절 중 다른 AGV로 재배정하는 정책 A는 이 절의 예외이며 [실행 계약](agv-order-execution.md#fms-재배정-정책-a-1118-확정)과 interface.md §3.9 4-1을 따른다.

1. 요청 actionId와 actionType=cancelOrder가 일치하며 actionStatus=FINISHED.
2. orderId와 orderUpdateId가 취소 대상 시도와 일치. orderUpdateId는 더 이상 0 고정이 아니다.
3. driving=false, nodeStates=[], edgeStates=[].
4. lastNodeId와 위치는 취소가 끝난 실제 노드다. 새 order는 이 노드에서 시작한다.
5. loads를 확인한다. 빈 경우에만 기존 작업의 실제 픽업·하역 상태와 생산 코어를 대조한 후 다른 AGV 재배정을 결정한다. 적재물이 있으면 자동 재배정 금지: 기존 AGV의 후속 운송/복구 정책이 필요하다.

orderId=''를 완료 조건으로 쓰지 않는다. 취소 후 orderId와 lastNodeSequenceId를 보존한다. 취소는 생산 코어의 픽업/배송 완료를 의미하지 않고 화물을 삭제하지도 않는다.

## FMS에서 함께 수정할 부분

- 취소 대기 중 task를 취소/재배정 처리 흐름에 유지하고 로봇을 먼저 해제하지 않는다.
- cancel ACK 처리를 일반 TaskBoard.onAgvProgress의 배송 완료 추정보다 먼저 적용한다. 취소가 목적 노드에서 끝나도 COMPLETED 배송으로 바꾸지 않는다.
- T3-43 브랜치의 VdaParser는 instant action 결과를 order 완료 판정에서 제외하는 수정이 확인됐다. 취소 ACK 우선 처리와 task 상태 전이는 실제 MQTT 통합 시험에서 함께 검증한다.
- 요청한 actionId만으로 ACK를 연관시킨다. 과거 다른 액션의 FINISHED나 단순 driving=false로 취소 성공을 판단하지 않는다.
- 상태 QoS0 손실 시 동일 actionId·같은 내용으로 재요청 가능. 새 ID로 자동 재시도하지 않는다.

## 검증

전체 simulators unittest 112개 PASS. 신규 12개는 pause/resume ACK, 다음 노드 취소, ID 보존, 새 order 전 취소 장벽, 적재/하역 중 취소, 중복·지연 취소, 미지원/잘못된 입력, 다른 로봇, 무주문 취소, pause 중 취소를 검사한다.
실제 브로커·실제 FMS와의 T3-43 통합 시험: NOT_RUN. 담당자에게 이 문서를 공유하고 정상 취소·중복 취소·적재 취소·취소 타임아웃을 공동 확인한다.


## T3-27 취소 후 동일 작업 재할당 — orderUpdateId 정책

구현: 현재 로봇이 보존한 orderId에 대해 취소 FINISHED 후 **더 높은 orderUpdateId**를 수락한다. 정상 완료 후 동일 주문의 유효한 후속 경로도 같은 규칙으로 수락한다. 11/18부터 진행 중에도 기존 base 끝에서 이어붙이는 horizon 갱신을 지원한다. 확정 base 변경은 취소 완료 후 새 orderId가 필요하다. 전체 VDA 기능 지원을 의미하지 않는다.

| 요청 | 시뮬레이터 처리 |
|---|---|
| 수락 이력이 있는 동일 orderId + 동일 update | 중복으로 처리, 현재 State 보고, 실행·경로 초기화 없음 |
| 수락 이력보다 낮은 update | orderUpdateError, 현재 주문/버전 유지 |
| 현재 orderId + 높은 update, 진행 중 | 기존 base 불변, 마지막 base 노드를 앵커로 horizon 갱신 수락 |
| 현재 orderId + 높은 update, 취소 중/통신 복귀 장벽 | 거절. 취소 FINISHED 대기 필요 |
| 현재 orderId + 높은 update, 취소/완료 후 | 현재 노드와 마지막 sequence가 연결되면 수락 |
| 해당 로봇이 처음 받는 orderId | 첫 노드 sequence=0. update는 UInt32로 0 이상 허용 |
| 다른 작업으로 이미 전환된 과거 orderId | 동일/낮은 update는 재실행하지 않음. 높은 update도 거절. 새 orderId로 재계획하거나 해당 작업의 현재 로봇/시도를 명확히 정리해야 함 |

### 같은 로봇에 다시 할당

예: 취소 완료 State가 다음과 같을 때:

```json
{"orderId":"TASK-123","orderUpdateId":0,"lastNodeId":"V_CB2","lastNodeSequenceId":2,"driving":false,"nodeStates":[],"edgeStates":[]}
```

FMS는 취소 actionId의 FINISHED도 확인한 뒤 다음 요청을 만든다.

- orderId=TASK-123, orderUpdateId=1.
- nodes[0].nodeId=V_CB2, nodes[0].sequenceId=2.
- 다음 edge sequenceId=3, 다음 node sequenceId=4. 이후도 +1/+2로 연속.
- 경로는 기준정보에서 계산한다. 예시의 노드명만 복사해 경로를 발명하지 않는다.
- 수락 State가 (TASK-123, 1)과 새 경로를 보고하는지 확인한다. 다시 보내면 같은 update=1을 사용한다. 재전송마다 버전을 올리지 않는다.
- 다음 취소에는 새로운 actionId를 쓴다. 과거 취소 actionId 재전송은 새 시도를 취소하지 않는다.

### 다른 로봇으로 재배정

기존 로봇에서 취소 완료 + loads=[]를 확인한 후 재배정한다. 새 로봇이 해당 orderId를 처음 받는 경우 같은 task_id/orderId와 증가한 시도 update를 받을 수 있지만 **sequenceId는 그 로봇에서 0부터** 시작한다. 첫 노드는 새 로봇의 실제 현재 노드다. 원래 로봇의 마지막 sequence를 새 로봇에 복사하지 않는다.

단, 대상 로봇이 그 task를 과거에 이미 수행/취소하고 다른 작업으로 전환한 이력이 있으면 위의 과거 order 제한이 적용된다. 이 사례는 FMS의 task/order 식별 정책을 추가 합의해야 하며 자동 재시도로 해결하지 않는다.

적재 중 취소는 계속 자동 타 로봇 재배정을 금지한다. 동일 로봇·동일 작업을 높은 update로 재개하면 loads를 보존하고 다시 pick하지 않는다. 다른 작업은 적재 중 수락하지 않는다.

### FMS 변경 필요

- VdaOrderBuilder.build()의 update=0 고정을 인자로 바꾸고, 같은 로봇 재시도에서는 시작 sequence offset을 인자로 받는다. 실제 nodes/edges의 sequence 모두 함께 조정한다.
- State 파서/로봇 현재 상태에 orderUpdateId와 lastNodeSequenceId를 보존한다. 확인 시 orderId만 비교하면 과거 시도의 지연 State를 현재 시도로 오인할 수 있다.
- 생산 fms/task에는 기존 task_id를 유지한다. 위 변경은 FMS 명령/State 상관관계이며 생산 코어의 픽업·배송을 중복 실행하는 근거가 아니다.
- 모든 수락 버전 이력은 로봇 프로세스 메모리 범위다. 재시작 후 세션 재동기화 정책은 별도다.

검증: 전체 simulators 141개 PASS(기존 130 + order update 11), 실제 FMS/MQTT 통합은 NOT_RUN.
