# AGV 이상 상황별 판단 (초안)

상태: **초안, 팀 승인 전.** 11/20 성원·승재 의견을 반영했다(성원: 값 이름·계약 방향 동의, ACK와 재개 분리, 취소 확인 조건 확대 / 승재: 시뮬레이터 범위, 픽업 노드는 적재 중에도 `nodeStates`에 남음, ACK와 재개 분리). **팀 합의가 확인되지 않은 신규 구현·재개 계약은 "제안"으로 둔다.** 확정되면 `interface.md`(알림 메시지·API)와 ADR로 옮긴다.
관련: T3-27(재배정), T3-44(충전), T3-75(진행 없음 경보), T3-77(#114, 빈 채로 멈춘 AGV 재배정). 현재 구현 열은 원격 main `7884601`(11/20) 코드를 읽어 확인했다. 그 뒤 #114(`3c84cfe`), #120(T3-87), #121(T3-86 `pickup_eta_s`, `6c9e396`)이 병합됐다. 11/20 16시 기준으로 `MessageValidator`·마이그레이션 목록(V9가 마지막)·`pickup_eta_s` 관련 `FmsMqttHandler`만 다시 읽었고 나머지는 `7884601` 기준 그대로다(확인 필요). `pickup_eta_s`(BF 슬롯 해제 ETA)는 이 문서의 FATAL·적재 이상과 별개다. #111(T3-76)은 AGV 오류를 경보로 보여 주는 쪽이며 FATAL 판정·`BLOCKED`·재배정은 main에서 찾지 못했다. 시험은 실행하지 않았다.

## 1. 방향 (팀 확인 중)

| # | 결정 | 내용 |
| --- | --- | --- |
| D1 | 문제 AGV는 사람이 대응한다 | 문제가 생긴 AGV는 설비담당자에게 알림을 보내 사람이 조치한다 |
| D2 | 이상 판정 기준 | `errors[]`에 `FATAL`이 1건 이상이면 이상. `WARNING`은 화면 표시만 하고 task는 막지 않는다 |
| D3 | 복구 | FATAL이 사라져도 자동 재개하지 않는다. 경보 ACK는 "인지" 기록일 뿐이고, 고장 해소·현장 확인·**명시적 재개 요청**을 구분한다. ACK만으로 AGV가 움직이지 않는다(제안) |
| D4 | 적재 중 고장 | 재배정하지 않는다. 설비담당자에게 회수·키트 이동을 요청한다 |

## 2. 현재 구현과의 차이

| 항목 | 지금(`fms/`) | 이 문서가 요구하는 것 |
| --- | --- | --- |
| 통신 끊김(S4~S6, S9) | **구현됨(T3-27, #98).** 5초 초과 또는 OFFLINE/CONNECTIONBROKEN이면 `LOST`, task는 `BLOCKED(AGV_LOST)`. 재배정 대기 뒤 마지막 state에서 적재가 없고 주행 중이며 픽업 노드가 남은 task만 `REASSIGN_AGV_LOST`로 재배정, 그 밖(적재·도착·정차·state 모름)은 `BLOCKED` 유지. 복구되면 해제·재개, 재배정이 됐다면 복귀 AGV는 격리하고 취소를 먼저 보낸다 | 유지. 설비담당자 알림 추가 |
| `errors[]` | **미구현.** `VdaParser`가 개수만 읽는다. 개수가 1 이상이면(WARNING 포함) `idle()`이 거짓이 되어 새 task 배차·충전 order에서 제외된다 | `errorLevel`을 읽어 FATAL 판정. WARNING은 제외하지 않는다(S7) |
| FATAL 대응(S1~S3, S8) | **미구현.** `BLOCKED(AGV_FAULT)`, `REASSIGN_AGV_FAULT`, 확인 후 재개 모두 없다. 재배정 이유 값은 `NEAREST`, `REASSIGN_CELL_FAULT`, `REASSIGN_AGV_LOST`, `MANUAL`(#114가 `REASSIGN_AGV_STALLED` 추가) | D5 표의 규칙 구현 |
| 알림 | 백엔드 경보(`COMM_LOST` AGV 대상, `AGV_STALLED`)는 있다. AGV FATAL용 경보 종류는 없다. 역할은 `ADMIN`·`OPERATOR`뿐 | 확인 필요(§5) |
| 시뮬레이터 | `errors[]`는 만들지만 `errorLevel`은 항상 `WARNING`이다(`simulators/agv/vehicle.py`). FATAL을 만들 수 없다 | FATAL 시험용 주입 필요 |

## 3. 판단 표

적재 여부와 대체 AGV 유무로 나눈다. 이상 감지 원인은 통신 끊김(`LOST`)과 FATAL 오류 둘이다.

| # | 상황 | 적재 | 대체 AGV | 시스템 동작 | 설비담당자 알림 | 사람 개입 |
| --- | --- | --- | --- | --- | --- | --- |
| S1 | 통신 정상, FATAL 보고 | 없음(조건은 §5-3. 픽업 도착·취급 중은 제외) | 있음 | 취소 확인(§4-4) 뒤 task를 다른 AGV로 재배정(이유 `REASSIGN_AGV_FAULT`). 문제 AGV는 후보에서 제외 | "AGV 점검 필요" | 점검 후 확인 |
| S2 | 통신 정상, FATAL 보고 | 없음 | 없음 | task `BLOCKED(AGV_FAULT)`. 문제 AGV 후보 제외. 라인 정지 위험은 기존 권고가 계산 | "AGV 점검 필요, 대체 AGV 없음" | 점검 후 확인 |
| S3 | 통신 정상, FATAL 보고 | 있음 | (무관) | 재배정하지 않음. task `BLOCKED(AGV_FAULT)`. 위험 계산은 기존 권고가 담당 | "AGV 회수와 키트 이동 필요" | 현장에서 회수·이동 |
| S4 | 통신 끊김(`LOST`) | 없음 | 있음 | **구현됨(T3-27).** 재배정 대기 뒤 조건을 만족하면 `REASSIGN_AGV_LOST`로 재배정, 복귀 AGV는 격리하고 취소 선행. 알림은 아직 없음 | "AGV 통신 끊김" | 통신 복구 확인 |
| S5 | 통신 끊김(`LOST`) | 없음 | 없음 | `BLOCKED(AGV_LOST)` | "AGV 통신 끊김, 대체 AGV 없음" | 통신 복구 확인 |
| S6 | 통신 끊김(`LOST`) | 있음 | (무관) | 재배정하지 않음. `BLOCKED(AGV_LOST)` | "AGV 통신 끊김, 적재 중. 현장 확인 필요" | 현장 확인 |
| S7 | WARNING만 보고 | (무관) | (무관) | 변화 없음. 화면에 경고 표시 | 없음 | 없음 |
| S8 | FATAL이 사라짐 | (무관) | (무관) | 자동 재개하지 않음. `BLOCKED` 유지, 확인 대기 | "AGV 오류 해소, 확인 필요" | 설비담당자가 현장 확인 뒤 **명시적 재개를 요청**하면 재개(ACK만으로는 재개하지 않음) |
| S9 | 통신 끊김 후 복구 | (무관) | (무관) | 현재 동작 유지: `BLOCKED(AGV_LOST)` 해제하고 재개. 재배정이 이미 됐다면 §4 | 없음 또는 "복구됨" | 없음 |
| S10 | 경로상 정지: 교착 의심(`DEADLOCK_SUSPECTED`) | (무관) | (무관) | 자동 해소·재배정·우회를 하지 않는다. 탐지·BLOCKED는 T3-42(#112)가 맡고, 이 문서는 알림만 정한다. 경보 1건(`TASK_BLOCKED`, 원인 `DEADLOCK_SUSPECTED`, 등급 CRITICAL 제안) | "AGV 교착 의심, 현장 확인 필요" | 현장에서 AGV 이동·정리 후 명시적 재개 요청 |

S4의 "적재 없음" 판정은 FMS가 마지막으로 받은 보고(`fleet.lastReport`)에 의존한다(승재 11/20). DWELL 보고를 받은 뒤 끊기면 `driving=false`와 후보 조건(단절 전 `ASSIGNED`/`TO_PICKUP`)으로 제외된다. 그러나 도착·적재 보고를 잃은 채 끊기면 마지막 보고가 `loads=[]`·`driving=true`·픽업 노드 남음일 수 있어 "적재 중 재배정 위험 없음"으로 확정하지 않는다. **DWELL 보고 수신 시 제외됨. 도착·적재 보고 유실 뒤 단절은 별도 검증 필요**(① 픽업 전 단절 ② DWELL 보고 수신 후 단절 ③ 도착·적재 보고 누락 후 단절 ④ 복귀 후 원래 AGV 격리·취소·`loads` 보존, `loads` 필드 없음과 빈 배열 구분 포함). 재현 시험은 아직 실행하지 않았다. legacy는 pick `actionStates`가 없어 action 기반 조건을 그대로 적용하지 않는다.

적재 여부는 VDA `state.loads[]`만으로 판단하지 않고 현재 노드·sequence·그 order의 pick action 상태와 함께 본다. `loads` 필드가 없으면 모르는 것이므로 적재 중으로 본다(§5-3).

## 4. 지켜야 할 규칙

1. **한 task는 한 AGV만 수행한다.** 재배정하면 원래 AGV의 order를 먼저 취소하고 새 AGV에 보낸다. 원래 AGV가 복구돼도 이미 넘어간 task를 다시 수행하지 않는다.
2. **고장 AGV는 후보에서 제외한다.** FATAL이 해소되고 설비담당자의 명시적 재개 요청이 있기 전까지 새 task를 받지 않는다(ACK만으로는 풀지 않는다).
3. **알림은 같은 이상에 한 번만 보낸다.** 같은 FATAL이 계속 오면 매 state마다 알리지 않는다(중복 알림 방지, 같은 사건이 두 번 와도 결과가 같게).
4. **이중 수행을 막는 방법은 상황에 따라 다르다(제안, 성원 11/20 방향 동의).**
   - 통신 끊김(S4): 끊긴 AGV에는 취소를 보낼 수 없으므로 현재 구현(#98)을 유지한다. 재배정 시 원래 AGV를 격리하고, 복귀하면 취소를 먼저 보내며, `FINISHED`·경로 없음·적재 없음을 확인한 뒤에만 후보로 돌린다.
   - FATAL(S1): AGV가 온라인이므로 **취소를 먼저 보내고, 다음을 모두 확인한 뒤에만 재배정**한다: 보낸 취소 요청과 order 일치(같은 actionId의 `FINISHED`), 주행 정지, 빈 경로, **명시적으로 빈 `loads`**. 실패하거나 시간 안에 확인되지 않으면 재배정하지 않고 `BLOCKED(AGV_FAULT)`와 후보 제외를 유지해 사람이 본다(S2와 같은 처리).
   - 취소 재전송 규칙은 지금 없다(코드 주석). 이번 범위에서 제외하고 별도 이슈로 적는다.

## 5. 확인 필요 (11/20 성원·승재 의견 반영. 이 표의 "방향"은 팀 합의 전 제안이다)

| # | 항목 | 이유 |
| --- | --- | --- |
| 1 | **방향(제안).** 설비담당자 알림은 기존 경보 체계(`/api/recommendations`, `/topic/alerts`)에 AGV 경보 `type`(`AGV_FAULT`, 통신 끊김은 기존 `COMM_LOST`)을 추가한다. 수신은 OPERATOR·ADMIN(별도 "설비담당자" 역할을 만들지 않는다). 같은 AGV·같은 원인은 열린 경보 하나를 갱신한다(§4-3). 화면 알림만, 외부 문자·메신저는 범위 밖 | 계약(`interface.md`)에 `type` 값 추가는 Interface 세션 경유. 성원: `AGV_FAULT` 이름 동의. 알림 담당(지우)·화면(재원) 답은 아직 확인하지 않음 |
| 2 | **방향(제안).** 지금 시뮬레이터는 WARNING만 만들고(`vehicle.py:138`), 정상 order를 받으면 `errors`를 지운다(`vehicle.py:95`). `advance`에는 FATAL 정지 조건이 없다. 그래서 `--fault` 옵션 하나가 아니라 **시험 계획**으로 둔다: 주입한 고장 상태를 WARNING과 분리해 유지, 이동·취급 정지, 새 order 거부, 해소와 재개 구분. 적재 중 고장(S3) 시점은 "적재 후 N초"가 아니라 pick 완료·`loads` 전이 시점 기준(적재 중은 pick RUNNING·DWELL 시작, 적재 후는 `loads`가 생긴 시점) | 승재: 구현 가능하나 runner 주입·코어 상태·명령·시험이 필요해 소요 시간 확약 어려움. 오늘(11/20) ETA 연동을 밀어내는 확정 과업으로 잡지 않음 |
| 3 | **방향(제안, 11/20 수정).** 적재 판단에 `state.loads[]`를 쓰되 **단독으로 쓰지 않는다.** 시뮬레이터에서 픽업 노드는 적재(DWELL) 중에도 `nodeStates`에 남는다(`pending_nodes()`가 DWELL·`action_blocked`일 때 `path[idx:]`를 반환, 승재 확인). 따라서 "`loads`가 비어 있음 + 픽업 노드가 남음"만으로 픽업 전이라고 보면 **싣는 중인 AGV를 재배정할 수 있다**(D4 위반). S1 조건은 현재 노드·sequence·그 order의 pick action 상태·`loads`를 함께 보고 **픽업 도착·취급 중은 재배정에서 제외**한다. `loads` 필드가 없으면 "모름"이므로 적재 중으로 보고 재배정하지 않는다(지금 `VdaParser`의 `loaded`는 필드가 없어도 false) | **legacy 시뮬레이터는 pick `actionStates`가 없다.** 그 경로의 판정은 따로 정해야 함(미정). 통신 끊김 재배정(#98)의 같은 조건(`loads` 없음 + 픽업 노드 남음 + `driving`)도 같은 위험이 있는지 확인 필요 |
| 4 | **방향(제안, 성원 동의).** §4-4 참고. S4는 #98 구현 유지, S1은 취소 확인(요청·order 일치, 주행 정지, 빈 경로, 명시적 빈 `loads`) 뒤 재배정, 취소 재전송은 별도 이슈 | 취소 재전송 이슈 등록 필요(Jira). 시간 초과 기준값 미정 |
| 5 | **방향(제안, 11/20 수정).** 기존 `POST /api/recommendations/{id}/acknowledgements`는 **"인지" 기록으로만** 쓴다. FMS 재개는 별도 **명시적 요청**으로 분리한다(고장 해소, 현장 확인, 명시적 재개를 구분하고, ACK만으로 AGV가 움직이지 않게 한다) | 재개 요청의 계약(토픽·API·권한·감사 로그)은 신규이며 Interface 세션 경유. 성원·승재 모두 분리를 요청 |
| 6 | **방향(제안, 성원 동의).** 값 이름은 `REASSIGN_AGV_FAULT`와 `block_cause`의 `AGV_FAULT`(기존 `REASSIGN_AGV_LOST` ↔ `AGV_LOST`와 짝). 둘을 **한 번에** 넣는다(`block_cause`는 문서만, 마이그레이션 영향은 `reason` CHECK 하나). 고칠 곳: `interface.md` §3.7·§3.8, `MessageValidator`(47행), `V5` reason CHECK(새 마이그레이션), `Dispatcher.AssignmentReason`, `FmsMessages`(127행, `prev_agv_id` 조건이 이름 문자열 비교), 프론트 `format.js`·`TaskHistoryTab.vue`·i18n 5개 언어·`ui-catalog.json`, `docs/api/tracking.md` | **#114(`REASSIGN_AGV_STALLED`)와 같은 CHECK·`MessageValidator`를 건드린다.** CHECK는 V10 변경안으로 남아 있으므로 이 값은 그 변경안에 합친다(§6-0). **V10이 실제로 적용됐는지 먼저 확인**(성원). 마이그레이션은 AGENTS.md §10에 따라 AI가 만들지 않고 변경안만 제시 |

## 6. 구현 순서 제안

통신 끊김(S4~S6, S9)은 구현이 끝났다. 남은 순서:

0. **#114는 11/20 병합됐다(`3c84cfe`).** `MessageValidator`에 `REASSIGN_AGV_STALLED`가 들어갔고, `reason` CHECK는 "V10 변경안"으로 남아 있다(코드 주석). `REASSIGN_AGV_FAULT`는 **같은 V10 변경안에 합쳐서** 사람이 한 번에 검토하게 한다(마이그레이션을 따로 만들지 않는다). 11/20 16시 main에서 마이그레이션 마지막 파일이 V9임을 확인했다(V10은 아직 적용 전). 변경안의 위치는 확인 필요(지우 답변 대기).
1. 계약 먼저(Interface 세션): `block_cause`에 `AGV_FAULT`(§3.7)와 재배정 `reason`에 `REASSIGN_AGV_FAULT`(§3.8)를 한 번에, AGV 경보 `type`, 확인 뒤 FMS 재개 경로. `reason` CHECK 마이그레이션은 **사람이 검토하는 변경안**으로만 제시한다.
2. 시뮬레이터 FATAL 주입을 **시험 계획**으로 잡는다(§5-2, 승재와 범위·일정 협의). 이게 있어야 아래 3~5를 브로커로 시험할 수 있다. 일정은 확정하지 않는다.
3. `VdaParser`가 `errorLevel`을 읽도록 확장 + `loads` 필드 없음은 "모름"으로 구분 + 테스트(FATAL 있음/없음, WARNING만, 같은 state 두 번, `errors` 비었거나 필드 없음, `loads` 필드 없음). WARNING은 배차 제외 조건에서 뺀다(S7).
4. FATAL을 `BLOCKED(AGV_FAULT)`로 연결(통신 끊김 처리와 같은 구조). 재배정 없이 막기만 하는 S2·S3부터.
5. 적재 여부와 취소 확인에 따른 재배정 분기(S1: 현재 노드·sequence·pick action 상태·명시적 빈 `loads`로 픽업 도착·취급 중을 제외 + §4-4의 취소 확인을 모두 만족한 뒤에만).
6. 알림, ACK(인지), 별도 명시적 재개 요청(S8, D3, §5-1·5-5).
7. 별도 이슈: 취소 재전송 규칙(§5-4).

## 7. 적재 이상 (제안, 팀 확인 필요)

AGV가 보고하는 `state.loads[]`와 FMS가 아는 task 단계·기대 적재물(차체 `body_no`, 없으면 `task_id`)이 어긋나는 경우다. 판정 근거는 VDA state뿐이다. 상태: **제안.** 11/20 원격 main `3c84cfe`의 `TaskBoard.onAgvProgress`를 읽고 확인했다.

### 7.1 대응 원칙

- 적재가 얽힌 이상은 **자동 보정·자동 재배정을 하지 않는다.** 어디에 무엇이 실려 있는지 불확실하면 다른 AGV가 대신할 수 없다(D4와 같은 이유).
- task는 `BLOCKED`로 두고 `block_cause`에 사유를 남기며, 설비담당자에게 알린다(경보는 §5-1의 AGV 경보를 쓰고 원인 문구로 구분한다).
- 해소 뒤 재개는 사람이 현장을 확인하고 명시적으로 요청한 뒤에 한다. 경보 ACK는 인지 기록일 뿐이다(D3).
- `loads` 필드가 없으면 이상으로 보지 않고 "모름"으로 둔다. 모름은 적재 중으로 간주해 재배정만 막는다(§5-3).

### 7.2 판단 표

| # | 상황 | 판정 근거 | 지금(main `3c84cfe`) | 제안 동작 | 사람 개입 |
| --- | --- | --- | --- | --- | --- |
| L1 | 다른 차체·적재물을 실음(잘못된 셀 픽업 등) | task `TO_PICKUP`·`LOADING` + `loads`가 비어 있지 않음 + 기대 적재물이 없음 | **구현됨.** 보정하지 않고 `BLOCKED(LOAD_MISMATCH)` | 유지. 설비담당자 알림 추가(경보 1건, `TASK_BLOCKED`·원인 `LOAD_MISMATCH`, 등급 WARNING 제안. 알림은 아직 없음) | 실린 차체 회수, 올바른 차체 확인 |
| L2 | 픽업 노드를 지났는데 싣지 못함 | task `TO_PICKUP` + 픽업 노드가 `nodeStates`에서 빠짐(출발 뒤에야 빠짐. 적재 중에는 남음, §5-3) + `loads`가 확실히 빈 배열 | 없음. 단계가 `TO_PICKUP`에 머물고 "진행 없음" 경보(T3-75)가 뒤늦게 열릴 수 있음 | `BLOCKED(LOAD_MISSING)` 후 알림. 재배정하지 않음 | AGV와 BF 확인 |
| L3 | 가는 도중 적재물이 사라짐(떨어뜨림) | task `TO_DROPOFF` + `loads`가 확실히 빈 배열 | 없음 | `BLOCKED(LOAD_MISSING)` 후 알림 | 현장 확인 |
| L4 | 하역을 못 함 | order 완료(`orderFinished`) 보고인데 `loads`가 남아 있음 | 없음. 완료 판정은 위치·주행·order 완료만 보고 `loads`는 보지 않는다 | `COMPLETED`로 넘기지 않고 `BLOCKED(LOAD_RESIDUAL)` 후 알림 | 차체 이동 |
| L5 | 빈 AGV여야 하는데 `loads`가 남음(새 task 받기 전) | task 없음 + `loads`가 비어 있지 않음 | 확인 필요(배차 후보 조건이 `loads`를 보는지 못 읽음) | 배차 후보에서 제외하고 알림 | 차체 회수 |
| L6 | `loads` 필드가 없음 | 필드 없음 | 지금 파서는 필드 없음도 "적재 없음"으로 읽음 | "모름"으로 구분(§5-3). 이상 알림은 내지 않고 재배정만 막는다 | 없음 |

L2·L3은 "AGV가 빈 배열을 보고함"과 "필드가 없음"을 반드시 구분해야 한다. 구분하지 않으면 L6이 L2·L3으로 오탐된다.

### 7.3 `block_cause` 값 (제안)

| 값 | 의미 | 상태 |
| --- | --- | --- |
| `LOAD_MISMATCH` | 다른 적재물을 실음 | main에 있음. `interface.md` §3.7 표에 없으면 추가 확인 필요 |
| `LOAD_MISSING` | 적재해야 하는데 비어 있음 | 제안 |
| `LOAD_RESIDUAL` | 하역 뒤에도 적재물이 남음 | 제안 |

`block_cause` 값 자체는 DB 변경 없이 문서(`interface.md` §3.7)만 바꾸면 된다. 계약 변경이라 Interface 세션을 거친다.

### 7.3-1 알림 구현 방향 (제안)

main `8de693f` 기준 백엔드 `alert` 패키지에는 task `BLOCKED`·`block_cause`를 보는 규칙이 없다. 그래서 L1(`LOAD_MISMATCH`)과 교착(S10) 알림은 새 규칙이 필요하다.

- 경보 type은 하나(`TASK_BLOCKED`)로 하고 원인은 `block_cause`와 문구로 구분한다. L2~L4 값이 늘어도 DB를 다시 고치지 않는다.
- `fms/task`가 `status=BLOCKED` + 대상 `block_cause`이면 경보를 열고, 해제되면 닫는다. 같은 AGV·같은 원인은 열린 경보 하나를 갱신한다.
- 새 type은 `ck_alert_type` 변경이 필요하다. 마이그레이션은 사람이 검토해 반영하고, #114의 V10 변경안과 합쳐 한 번에 본다.
- 교착 알림은 `DEADLOCK_SUSPECTED`가 main에 들어오는 #112 병합 뒤에 시험할 수 있다(점유 기능 기본 꺼짐). `LOAD_MISMATCH`를 먼저 한다.

### 7.4 확인 필요

1. L2·L3 판정에 쓰는 "빈 배열 vs 필드 없음" 구분은 `VdaParser`의 `loadIds`(필드 없음 = null)로 가능해 보이나, 배차·진행 보정 쪽이 이를 일관되게 쓰는지는 확인하지 못했다.
2. 싣는 동안(`LOADING`)과 내리는 동안(`UNLOADING`)은 `loads`가 일시적으로 비는 것이 정상이다(시뮬레이터 README). 그래서 L2·L3은 `LOADING`·`UNLOADING` 단계를 제외했고, L4는 order 완료 보고에서만 본다. 실제 AGV의 보고 시점은 시뮬레이터 밖에서 확인하지 못했다.
3. L4·L5가 지금 배차·완료 판정에 이미 반영돼 있는지는 코드를 끝까지 읽지 못했다. 구현 단계에서 `TaskBoard`와 `FleetRegistry.idle()`을 다시 읽고 확정한다.
4. 픽업 노드가 `nodeStates`에서 빠지는 시점은 승재 확인으로 "적재(DWELL) 중에는 남고 출발 뒤 빠짐"으로 보이나, 판정 조건(L2)에 쓰기 전에 pick action 상태와 함께 시험으로 확인한다. legacy 경로는 pick `actionStates`가 없어 별도 판정이 필요하다.
5. `LOAD_MISSING`·`LOAD_RESIDUAL`을 L1과 한 경보로 묶을지 따로 둘지(§5-1의 "같은 AGV·같은 원인은 열린 경보 하나"와 맞춰 정한다).

## 8. 교착

대응은 S10으로 정했다: 자동 해소 없이 설비담당자에게 경보만 보낸다(11/20 사용자 결정). 점유(예약) 관리와 교착 의심 탐지는 T3-42(PR #112)가 맡는다. #112 브랜치는 사유 값 `DEADLOCK_SUSPECTED`를 쓰지만 main에는 아직 없다. 이 값은 #112 병합 전까지 **제안**이며, `interface.md`의 "T3-42 교착 규칙이 정해지면 값을 정한다"는 문구는 #112 병합 때 함께 정리한다. 알림 구현 방향은 §7.3-1을 따른다.
