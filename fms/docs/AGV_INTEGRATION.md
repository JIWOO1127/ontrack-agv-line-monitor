# FMS ↔ AGV 시뮬레이터 연동 준비 (T3-10 단계 5)

상태: **초안, 검토 요청** (11/16). 이 문서는 FMS(정예림)와 AGV 시뮬레이터(최승재)가 처음 붙기 전에 서로 맞춰야 할 것을 모았다.
아직 실제 시뮬레이터와 붙여 본 적이 없다. 아래 "예상 불일치"는 **FMS 코드를 읽고 추정한 것**이며, 시뮬레이터 쪽 구현을 확인하기 전까지는 가설이다.
근거: `docs/design/interface.md` §2·§3.9, `docs/design/master-data/`(`nodes`, `edges`, `stations`, `agvs`, `settings`), FMS 소스.

---

## 0. 먼저 읽을 요약

1. **가장 큰 위험: 픽업 노드에서 AGV 가 서야 한다.** FMS 는 한 task 를 order **하나**(`D_WB → … → D_BF → … → D_S2`)로 보낸다. 중간 노드 `D_BF`(픽업)에 AGV 가 `driving=false` 로 서야 FMS 가 `LOADING` 으로 넘어간다. 시뮬레이터가 노드를 멈추지 않고 지나가면 task 가 `TO_PICKUP` 에서 멈춘다. (§4 불일치 #1)
2. **완료 판정은 "남은 노드·간선 없음 + 마지막 노드에 정지"** 이다. 시뮬레이터가 완료 즉시 `orderId` 를 비우면 FMS 는 `UNLOADING` 에서 끝나지 못한다. (§4 #2)
3. **`edgeId` 가 확정되지 않았다.** 기준정보 `edges` 에 ID 열이 없어 FMS 는 `"{from}->{to}"` 를 만든다. (§4 #3)
4. 1대로 먼저 검증한다(§3). 나머지 AGV 는 state 를 보내지 않으면 후보가 되지 않는다.

---

## 1. 메시지 흐름

```
 OnTrack ──plan/released──────────────▶ FMS                (retained)
 설비 DAS ─vehicle/event(BODY_REGISTERED, STEP)─▶ FMS
 설비 DAS ─equip/{id}/status, line/BF/status────▶ FMS
 AGV 시뮬레이터 ─uagv/v2/ontrack/{agv}/state, /connection─▶ FMS
 FMS ──uagv/v2/ontrack/{agv}/order──────────────▶ AGV 시뮬레이터
 FMS ──ontrack/v1/fms/task, fms/assignment──────▶ OnTrack
```

차 한 대의 한 번 흐름(차체 task 두 건):

```
 시각  보내는 쪽        메시지                                   FMS 반응 / 기대
 ───── ────────────── ──────────────────────────────────────── ───────────────────────────────
  t0   AGV            state (idle, lastNodeId=D_WB)            이 AGV 를 후보로 인식
  t1   OnTrack        plan/released                            task 2건 PLANNED  (fms/task)
  t2   설비 DAS       vehicle/event BODY_REGISTERED            task 에 body_no 연결
  t3   설비 DAS       vehicle/event STEP BF ARRIVE             배차 → order 발행, fms/task ASSIGNED
  t4   AGV            state (orderId=T, driving=true)          fms/task TO_PICKUP
  t5   AGV            state (D_BF, driving=false, 남은 노드)    fms/task LOADING
  t6   AGV            state (D_BF, driving=true)               fms/task TO_DROPOFF
  t7   AGV            state (D_S2, driving=false, 남은 노드)    fms/task UNLOADING
  t8   AGV            state (D_S2, 남은 노드·간선 없음)         fms/task COMPLETED  (eta_s=0)
  t9   설비 DAS       vehicle/event STEP S2 END OK             두 번째 task(셀→검사) 배차
       …              (t4~t8 과 같은 순서, 픽업 D_S2, 도착 D_Q1)
```

토픽 규칙(`interface.md` §2): 발행자는 토픽마다 하나. `state` 는 QoS 1, 1초 주기 + 바뀔 때. `connection` 은 retained. FMS 의 `client_id` 는 `fms-1`, 시뮬레이터는 `agv-sim-N` 형식.

---

## 2. 시뮬레이터 담당자에게 확인할 질문

### A. 접속·토픽
1. 브로커 주소와 `client_id`(`agv-sim-?`), 세션 방식(cleanSession)은?
2. 구독하는 토픽은 `uagv/v2/ontrack/{agv_id}/order` 와 `/instantActions` 인가? AGV 6대 모두(`AGV-B01~B04`, `AGV-P01~P02`)를 시뮬레이션하나, 차체 4대만인가?
3. `connection` 은 retained 로 `ONLINE` 을 보내고, 비정상 종료 때 LWT 로 `CONNECTIONBROKEN` 을 보내도록 설정했나? 정상 종료는 `OFFLINE` 인가?

### B. state 발행
4. state 를 몇 초마다 보내나? **쉬는 동안에도** 보내나? (FMS 는 5초 동안 state 가 없으면 통신 끊김으로 본다.)
5. 시작 위치(`lastNodeId`)는 어디인가? FMS 는 기준정보의 노드 ID(`D_WB` 등)만 안다. 대기 위치 `ST-WAIT-B1` 의 노드는 `D_WB`.
6. order 를 받으면 몇 초 안에 state 의 `orderId` 를 바꾸나?
7. 노드를 지날 때 `lastNodeId`, `lastNodeSequenceId` 를 즉시 바꾸나?
8. 노드에서 멈추는 동안 `driving=false` 로 바꾸나? 픽업 노드(`D_BF`)에서 서나? (§4 #1)
9. `nodeStates`, `edgeStates` 는 order 진행에 따라 줄어드나? 완료 때 둘 다 `[]` 가 되나?
10. 완료 후 `orderId` 는 마지막 order 의 ID 를 유지하나, 비우나?
11. `actionStates`, `errors`, `loads`, `paused`, `batteryState.batteryCharge` 를 채우나? 차체를 실으면 `loads` 에 `BODY` 를 넣나?
12. `headerId` 는 AGV 마다 증가하나? 시뮬레이터를 다시 켜면 0 부터 다시 세나? (계약 D-029: 받는 쪽은 `serialNumber`+`headerId`+`timestamp` 로 중복을 막는다.)

### C. order 수신
13. FMS 의 order 에는 `nodePosition` 이 없다. 노드 좌표를 기준정보 `nodes.json` 에서 읽나?
14. 노드의 `actions` 가 비어 있다. 적재·하역 동작(`pick`/`drop` 등)이 필요한가, 도착 후 정지만 하면 되나?
15. 간선 ID 를 무엇으로 받나? (§4 #3) 같은 노드를 두 번 지나는 경로(`V_BF → D_BF → V_BF`)를 처리하나?
16. 같은 `orderId` 가 두 번 오면 한 번만 수행하나? `orderUpdateId` 를 어떻게 다루나?
17. 이미 order 를 수행 중인데 새 order 가 오면 어떻게 하나? (FMS 는 쉬는 AGV 에만 보내므로 정상 흐름에서는 없다.)
18. 경로에 없는 노드가 `lastNodeId` 가 되는 경우가 있나(경로 이탈)?

### D. 속도·배터리·교차로
19. 이동 속도는 기준정보(빈 차 1.2 m/s, 적재 1.0 m/s)를 쓰나? 교차로 저속(0.5 m/s), 도킹 접근(0.2 m/s)은?
20. 배터리 소모·충전은 시뮬레이터가 계산하나? 20% 아래로 내려가면 FMS 와 무관하게 알아서 충전하러 가나? (FMS 의 충전 관리 S08 은 아직 없다.)
21. 교차로 INT-01 의 점유를 시뮬레이터가 모델링하나? (FMS 의 교차로 대기 S05 는 아직 없다.)
22. 배속(`시간 배속`)은 1배 고정인가?

---

## 3. AGV 1대 최소 연동 시나리오

목적: FMS 가 실제 시뮬레이터의 state 로 task 를 `COMPLETED` 까지 끌고 가는지 확인한다.

**준비**
- 브로커 하나(팀 compose 또는 `fms/compose.fms.yml`)에 FMS(`fms-1`)와 시뮬레이터가 붙는다.
- 시뮬레이터는 **`AGV-B01` 한 대만** 켠다(나머지는 state 가 없으므로 후보가 아니다).
- `AGV-B01` 시작 위치 `D_WB`. 설비 DAS·OnTrack 은 아직 없으면 `mosquitto_pub` 로 대신한다(예시 메시지는 `docs/design/fixtures/`). 시험 메시지는 `plan_id=TEST-…` 로 구분한다.
- 관찰: `mosquitto_sub -v -t "uagv/v2/ontrack/#" -t "ontrack/v1/fms/#"`

**단계와 통과 기준**

| # | 하는 일 | 통과 기준 |
|---|---|---|
| 1 | 시뮬레이터 기동, state 가 1초마다 오는지 확인 | `lastNodeId=D_WB`, `driving=false`, `connection=ONLINE`. FMS 로그에 오류 없음 |
| 2 | 계획 발행(`CARGO` 1대), `BODY_REGISTERED` 발행 | `fms/task` 2건 `PLANNED`, `body_no` 가 붙음. order 없음 |
| 3 | `STEP step_id=BF phase=ARRIVE` 발행 | `…/AGV-B01/order` 1건, `orderId` = task id, 경로 첫 노드 `D_WB`, 마지막 `D_S2`. `fms/task` `ASSIGNED`, `from_station=ST-BF-OUT`, `to_station=ST-S2-N`, `eta_s>0` |
| 4 | 시뮬레이터가 order 수행 | `fms/task` 가 `TO_PICKUP → LOADING → TO_DROPOFF → UNLOADING → COMPLETED` 순서로 바뀐다(중간에 멈추면 §4 의 어느 항목인지 본다) |
| 5 | `STEP step_id=S2 phase=END result=OK` 발행 | 두 번째 order(`D_S2 → … → D_Q1`)가 같은 AGV 로 나가고 `COMPLETED` |
| 6 | 같은 `STEP` 을 같은 `msg_id` 로 다시 발행 | order·`fms/task` 가 늘지 않음 |
| 7 | 시뮬레이터를 5초 넘게 멈춤(또는 강제 종료) | FMS 가 해당 AGV 를 통신 끊김으로 보고, 진행 중 task 는 `BLOCKED` |
| 8 | 시뮬레이터 재기동 | state 가 다시 오면 task 가 원래 단계로 재개 |

**실패하면 먼저 볼 것**: `docker compose -f compose.fms.yml logs fms`(FMS), 시뮬레이터 로그, 위 `mosquitto_sub` 출력. FMS 는 형식이 틀린 메시지를 세어 버리고(`malformed`) 죽지 않는다.

---

## 4. 현재 FMS 와 시뮬레이터의 예상 불일치

`심각도`: 높음 = 이대로면 task 가 완료되지 않음 / 중간 = 동작은 하지만 결과가 어긋남 / 낮음 = 참고.

| # | 항목 | FMS 의 현재 동작 | 시뮬레이터가 다르면 | 심각도 |
|---|---|---|---|---|
| 1 | **픽업 정지** | order 한 개 안에 픽업(`D_BF`)과 도착(`D_S2`)이 모두 있고 노드 `actions` 는 빈 배열. 픽업 노드에서 `driving=false` 로 서야 `LOADING` | 멈추지 않고 지나가면 `TO_PICKUP` 에서 영원히 대기 | **높음** |
| 2 | **완료 판정** | `UNLOADING` 에서 `orderId`=task, `nodeStates=[]`, `edgeStates=[]`, 모든 `actionStates` FINISHED, 도착 노드, `driving=false` 가 한 번에 만족돼야 `COMPLETED` | 완료 즉시 `orderId` 를 비우거나, 남은 노드를 계속 보고하면 완료 불가 | **높음** |
| 3 | **`edgeId`** | `"{from}->{to}"`(예 `D_BF->V_BF`). 기준정보 `edges` 에 ID 열이 없고, 양방향 간선은 방향마다 ID 가 다르다 | 시뮬레이터가 간선 ID 를 기준정보에서 찾는다면 매칭 실패 | 중간 |
| 4 | **한 보고에 한 단계** | state 하나로 상태를 한 단계만 올린다(예: 도착과 완료가 한 보고에 같이 오면 두 번째 보고를 기다린다) | 완료 직전 state 가 한 번뿐이면 다음 주기 보고(1초)를 기다림. 주기가 길면 지연 | 낮음 |
| 5 | **쉬는 AGV 판정** | `ONLINE`, `errors` 비어 있음, `driving=false`, `lastNodeId` 있음. `paused`, `operatingMode`, 배터리는 보지 않는다 | 일시정지·수동 모드·저배터리 AGV 에도 order 를 보낼 수 있음 | 중간 |
| 6 | **알려지지 않은 노드** | `lastNodeId` 가 기준정보 노드가 아니면 경로를 못 찾아 task 가 대기(`UNKNOWN_NODE`) | 시뮬레이터가 다른 노드 ID 를 쓰면 배정되지 않음 | 높음 |
| 7 | **통신 끊김** | state 가 5초(기준정보 `통신 끊김 판정 시간`) 안 오면 끊김. 쉬는 동안에도 와야 한다. `connection` 이 `OFFLINE`/`CONNECTIONBROKEN` 이면 즉시 끊김 | 쉬는 동안 state 를 안 보내면 5초마다 끊김 | 중간 |
| 8 | **order 필드** | `headerId`(AGV 별 1부터), `timestamp`(UTC ms), `version=2.1.0`, `manufacturer=ontrack`, `serialNumber`, `orderId`, `orderUpdateId=0`, 노드 `released=true`, `actions=[]`. `nodePosition`·`horizon` 없음 | 노드 좌표·`horizon` 을 요구하면 거부 | 중간 |
| 9 | **`headerId`** | FMS 는 재기동하면 1부터 다시 센다. 수신한 state 의 `headerId`·`timestamp` 로 중복을 걸러내지 않는다 | 중복 state 가 와도 FMS 는 단계만 한 번 올리므로 대체로 무해 | 낮음 |
| 10 | **배터리·충전** | 배터리는 읽기만 하고 배정에 쓰지 않는다. 충전 이동(S08)은 없다 | 시뮬레이터의 저배터리 AGV 가 계속 배정 대상 | 중간 |
| 11 | **교차로** | INT-01 점유 대기(S05)가 없다. 두 AGV 가 같은 교차로로 동시에 갈 수 있다 | 시뮬레이터가 충돌을 모델링하면 서로 막힘 | 1대 시험에는 영향 없음 |
| 12 | **`instantActions`** | 발행하지 않는다(정지 권고 연동은 범위 밖) | 시뮬레이터가 구독만 해 두면 됨 | 낮음 |
| 13 | **같은 order 재발행** | 하지 않는다(task 마다 새 `orderId`). 재배정(S06)은 아직 없다 | AGV 끊김 시 FMS 는 task 를 `BLOCKED` 로 두고 재개만 한다 | 낮음 |
| 14 | **`task_id` 형식** | `{plan_id}-{seq}-{unit}-L{leg}`(예 `PLAN-1-1-1-L1`). 계약 예시는 `T-000123` | 시뮬레이터가 형식을 가정하면 어긋남(불투명 문자열로 다뤄야 함) | 낮음 |
| 15 | **셀 없는 사양(CHASSIS)** | 차 1대당 task **1건**(BF → Q1). `fms/task` 의 `to_station` 이 `ST-Q1-IN`, order 의 마지막 노드가 `D_Q1`. 두 번째 구간(셀 → 검사)이 없다 | 시뮬레이터가 CHASSIS 도 두 구간으로 기대하면 어긋남 | 낮음 |

---

## 5. 연동 전에 팀이 확정할 인터페이스 규칙

각 항목에 **제안**을 적었다. 정해지면 `docs/design/interface.md` 와 FMS/시뮬레이터 코드를 같은 PR 에서 고친다.

| # | 정할 것 | 제안 | 정하는 사람 |
|---|---|---|---|
| 1 | 픽업·하역에서 AGV 가 서는 방법 | 노드 `actions` 에 `pick`/`drop` 을 넣지 않고, **order 의 픽업·도착 노드마다 AGV 가 정지**하도록 시뮬레이터가 구현. 또는 FMS 가 order 를 둘로 나눠 보내기(둘 다 `orderId` 규칙이 바뀐다) | 정예림·최승재 |
| 2 | 완료 표현 | order 가 끝나면 `nodeStates=[]`, `edgeStates=[]`, `driving=false`, `lastNodeId`=마지막 노드, **`orderId` 는 다음 order 를 받을 때까지 유지** | 최승재 |
| 3 | `edgeId` | 기준정보 `edges` 에 `edge_id` 열을 추가하거나, 팀이 `"{from}->{to}"` 를 계약으로 확정 | 기준정보 담당 + 정예림 |
| 4 | order·state 에 필수 필드 | 시뮬레이터가 필요한 필드(`nodePosition`, `horizon`, `actions`)를 정해 FMS 가 채운다 | 최승재 |
| 5 | `headerId` 의미 | AGV 별 증가, 재기동 시 0부터 다시 → 받는 쪽은 `serialNumber`+`headerId`+`timestamp`(계약 D-029) | 팀 |
| 6 | 초기 위치와 ID | 시뮬레이터는 기준정보 `agvs.home_station` 의 노드(`ST-WAIT-B1` → `D_WB`)에서 시작, 노드 ID 는 기준정보와 동일 | 최승재 |
| 7 | state 주기 | 쉬는 중에도 ≤ 1초(통신 끊김 판정 5초 이내) | 최승재 |
| 8 | 배터리·충전 주체 | 충전 이동 결정은 FMS(S08)가 한다면 시뮬레이터는 배터리 값만 보고. 지금은 시뮬레이터가 알아서 가지 않음 | 팀 |
| 9 | `task_id` 형식 | 불투명 문자열로 합의. 계약 예시(`T-000123`)와 맞출지 결정 | 팀 |
| 10 | 테스트 메시지 표시 | 시험용 `plan_id=TEST-…`, `body_no=PV5-…-9###` 와 운영 메시지 구분 | 팀 |
| 11 | **차량 이벤트 형식** | `interface.md` §3.5 를 정본으로 한다: `event_type`, `step_id`, `phase`, `msg_id`, 시각 `+09:00`, **`BODY_REGISTERED` 에 `plan_id`·`plan_seq` 포함**. Confluence 「OnTrack 작업지시서」(v3)의 이벤트 예시는 `type`·`zone_id`·`event`·`ts`(시간대 없음)로 다르고 `plan_id`·`plan_seq` 가 없다 → 설비 DAS·시뮬레이터가 어느 쪽을 보내는지 확인. FMS 는 `plan_id`·`plan_seq` 가 없는 등록 이벤트를 형식 오류로 버려 차량이 계획과 연결되지 않는다 | 서지우·설비 DAS·시뮬레이터 담당 |
| 12 | 셀 없는 사양(CHASSIS) | 차 1대당 task 1건(BF → Q1)으로 확정(작업지시서 "8번 단계 없음"). 두 구간으로 바꾸려면 팀이 다시 정한다 | 팀 |

---

## 6. 아직 모르는 것 (확인 필요)

- 시뮬레이터가 실제로 보내는 state 의 모양(필드 모두, 값 범위).
- 시뮬레이터가 기준정보 `nodes`/`edges` 를 읽는지, 별도 맵을 쓰는지.
- 적재·하역을 시뮬레이터가 어떤 방식으로 표현하는지(액션인지, 정지인지, 시간 지연인지).
- 위 불일치 표의 "심각도" 는 FMS 코드 읽기에서 나온 추정이며 실제 연동 결과로 갱신한다.
