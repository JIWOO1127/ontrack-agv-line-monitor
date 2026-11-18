# 시뮬레이터 출력 명세 — 생산 OPC UA / AGV MQTT

갱신: 2026-11-17. T3-18(T3-28 통합), Stage3-2 역할 합의 기준.
이 문서는 Confluence 「가상데이터 생성」 하단의 현행 출력 명세를 GitHub로 이관한 정본이다. 초기 구상과 구분한다. DAS MQTT 계약은 [interface.md](interface.md), 수집 매핑은 PM의 PR #52가 기준이다. 새 MQTT 토픽/필드를 임의로 추가하지 않는다.

## 1. 담당 경계

- 생산: plan/released·fms/task 픽업/배송 결과를 받고 가상 설비 동작/상태를 OPC UA로 제공. 배차·목적지·재배정 판단은 FMS 담당.
- 실물 PLC/인버터 상태는 DAS가 수집해 FMS/OnTrack에 전달. 11/18 PM 확정에 따라 생산 시뮬레이터도 두 실물 status를 구독해 S1 또는 Q1~Q3의 작업 시간만 동결·복구한다. 배차·목적지·재배정은 FMS 담당이다. [실물 입력 계약](physical-production-input.md)을 따른다.
- AGV: 개별 MQTT 클라이언트로 FMS order/instantActions를 실행하고 해당 AGV의 state/connection만 출력. OPC UA/설비 DAS를 거치지 않는다.
- S1-EQ1/EQ2 가상 Snapshot은 유지한다. 실물 PLC 상태와의 최종 필드 합치기는 DAS 책임이다. S1-PLC1/Q-CV1/충전기 가짜 OPC UA 상태 노드는 만들지 않는다.

실물 출력 정책 보완: S1-PLC1/Q-CV1 가상 생성은 코어에서 제거했다. 정식 OPC UA뿐 아니라 임시 --output mqtt의 초기/주기 상태와 사건도 실물 ID를 출력하지 않는다. 해당 실물 ID의 가상 고장 주입/예약도 허용하지 않는다. 기준정보의 실물 정의와 실제 DAS의 출력은 유지한다.

## 2. 주소 표기 — 실제 NodeId 기준

기본 endpoint: `opc.tcp://127.0.0.1:4840/ontrack/` (같은 PC). namespace URI: `urn:ontrack:production-sim`.
DAS는 URI로 namespace index를 찾는다. `ns=2`는 현재 시험의 예시이며 고정 계약이 아니다. 보안 None/Anonymous, 클라이언트 쓰기 불가. LAN/Docker 접근 주소는 공동 확인한다.

| 구분 | S2-EQ1 예 |
| --- | --- |
| 화면 탐색 경로(Browse) | `Objects → OnTrackFactory → Equip → S2-EQ1 → Snapshot` |
| 실제 변수 NodeId (정본) | `ns=<idx>;s=Equip.S2-EQ1.Snapshot` |
| namespace index=2일 때 | `ns=2;s=Equip.S2-EQ1.Snapshot` |
| Node-RED Inject topic 예 | `ns=2;s=Equip.S2-EQ1.Snapshot;datatype=String` |

`OnTrackFactory`는 탐색 루트다. **아래 변수 NodeId의 문자열 식별자에는 OnTrackFactory 접두사를 넣지 않는다.** `Equip/...` 같은 슬래시 표기는 루트 아래 상대 탐색 경로이고, 실제 NodeId는 점으로 연결한 문자열이다. `;datatype=String`은 Node-RED 패키지의 입력 힌트이며 실제 NodeId의 일부가 아니다.

## 3. 공정·구역별 출력

STEP 본문: `event_type=STEP`, `body_no`, `step_id`, `phase`, `result`, `ng_code`. 모든 사건은 §6의 seq/t/topic/body 봉투에 들어간다.

| 공정 | 의미 | 공정 사건 | 별도 구역 Snapshot |
| --- | --- | --- | --- |
| IN | 차체 등록 | BODY_REGISTERED: body_no, spec, plan_id, plan_seq | state, stop_reason |
| M1 | 도어 탈거 | ARRIVE → START → END | state, stop_reason |
| M2 | 와이어링 | ARRIVE → START → END | state, stop_reason |
| M3 | 크래시패드·헤드라이닝 | ARRIVE → START → END | state, stop_reason |
| M4 | 섀시 모듈·배터리 체결 | ARRIVE → START → END | state, stop_reason |
| M5 | 도어 재장착·후드·엠블럼 | ARRIVE → START → END | state, stop_reason |
| BF | 차체 대기 버퍼 | ARRIVE → 픽업 시 END | state, stop_reason, occupied, capacity |
| S1 | 패신저 조립 | ARRIVE → START → END, 판정 OK/NG | 셀 단위 별도 status 없음. 개별 설비 상태 제공 |
| S2 | 카고 조립 | ARRIVE → START → END, 판정 OK/NG | 위와 동일 |
| S3 | WAV 조립 | ARRIVE → START → END, 판정 OK/NG | 위와 동일 |
| S4 | 유연 조립 | ARRIVE → START → END, 판정 OK/NG | 위와 동일 |
| Q1 | 갭·단차 | ARRIVE → START → END, 판정 OK/NG | 개별 설비 상태 제공 |
| Q2 | 외관 비전 | ARRIVE → START → END, 판정 OK/NG | 위와 동일 |
| Q3 | 최종 육안 검사 | ARRIVE → START → END, 판정 OK/NG | 위와 동일 |
| OUT | 출고 | ARRIVE → END | 별도 구역 status 없음 |

판정은 조립/검사 END에만 OK/NG이고 그 외 result/ng_code는 null이다. NG 재작업은 같은 공정 START→END를 반복한다. 셀 전체 cycle_sec 하나를 사용하고 EQ1/EQ2 개별 타이머는 없다. cycle/잔여 시간 필드는 출력하지 않는다. WH/KT/충전 구역은 기준정보에 있으나 생산 공정으로 진행시키지 않는다.

## 4. 개별 설비 상태 — 19개

각 Snapshot은 String(JSON) 하나이며 `rev`, `t`, `state`, `current_body_no`, `alarm_code`를 포함한다. state는 RUN/IDLE/STOP/FAULT. 차량/알람이 없으면 null. IDLE도 완료 후 픽업 대기이면 차량 번호를 유지한다. 어느 필드든 바뀌면 rev가 증가하고 t가 갱신되며 같은 값이면 유지한다. t만으로 통신 단절을 판단하지 말고 Heartbeat를 사용한다.

| 설비 | 이름 | 실제 NodeId | 출력 |
| --- | --- | --- | --- |
| IN-EQ1 | 롤러 컨베이어 | `ns=<idx>;s=Equip.IN-EQ1.Snapshot` | 설비 상태 |
| M1-EQ1 | 도어 탈거 로봇 | `ns=<idx>;s=Equip.M1-EQ1.Snapshot` | 설비 상태 |
| M2-EQ1 | 작업대 | `ns=<idx>;s=Equip.M2-EQ1.Snapshot` | 설비 상태 |
| M3-EQ1 | 크래시패드 로봇 | `ns=<idx>;s=Equip.M3-EQ1.Snapshot` | 설비 상태 |
| M3-EQ2 | 작업대 | `ns=<idx>;s=Equip.M3-EQ2.Snapshot` | 설비 상태 |
| M4-EQ1 | 차체 리프터 | `ns=<idx>;s=Equip.M4-EQ1.Snapshot` | 설비 상태 |
| M5-EQ1 | 후드 로봇 | `ns=<idx>;s=Equip.M5-EQ1.Snapshot` | 설비 상태 |
| BF-EQ1 | 버퍼 롤러 컨베이어 | `ns=<idx>;s=Equip.BF-EQ1.Snapshot` | 설비 상태 |
| S1-EQ1 | 시트 투입 로봇 | `ns=<idx>;s=Equip.S1-EQ1.Snapshot` | 설비 상태 + 키트 사용/보충 사건 |
| S1-EQ2 | 시트 체결 너트러너 로봇 | `ns=<idx>;s=Equip.S1-EQ2.Snapshot` | 설비 상태 + 판정 사건 |
| S2-EQ1 | 파티션 장착 갠트리 | `ns=<idx>;s=Equip.S2-EQ1.Snapshot` | 설비 상태 + 키트 사용/보충 사건 |
| S2-EQ2 | 화물 고정 링 체결 로봇 | `ns=<idx>;s=Equip.S2-EQ2.Snapshot` | 설비 상태 + 판정 사건 |
| S3-EQ1 | 램프 장착 로봇 | `ns=<idx>;s=Equip.S3-EQ1.Snapshot` | 설비 상태 + 키트 사용/보충 사건 |
| S3-EQ2 | 램프 동작 시험기 | `ns=<idx>;s=Equip.S3-EQ2.Snapshot` | 설비 상태 + 판정 사건 |
| S4-EQ1 | 툴 체인저 로봇 | `ns=<idx>;s=Equip.S4-EQ1.Snapshot` | 설비 상태 + 키트 사용/보충 사건 |
| S4-EQ2 | 다축 너트러너 체결 로봇 | `ns=<idx>;s=Equip.S4-EQ2.Snapshot` | 설비 상태 + 판정 사건 |
| Q1-EQ1 | 3D 비전 측정 로봇 | `ns=<idx>;s=Equip.Q1-EQ1.Snapshot` | 설비 상태 + 판정 사건 |
| Q2-EQ1 | 터널형 카메라 프레임 | `ns=<idx>;s=Equip.Q2-EQ1.Snapshot` | 설비 상태 + 판정 사건 |
| Q3-EQ1 | 검사 조명 부스 | `ns=<idx>;s=Equip.Q3-EQ1.Snapshot` | 설비 상태 + 판정 사건 |

대표 설비 ID 기준이며 기준정보 qty만큼 노드를 늘리지 않는다(Q1 측정 로봇 qty=2도 Q1-EQ1 하나). 필드별 State/CurrentBody/AlarmCode/Revision 노드는 점검용이고 DAS는 Snapshot 한 개를 읽는다. 모든 설비 상태를 한 JSON으로 묶지 않는다.

```json
{"rev":3,"t":"2026-11-17T15:00:00.000+09:00","state":"RUN","current_body_no":"PV5-261117-0001","alarm_code":null}
```

## 5. 구역 상태·재고 주소

### 구역 상태 — 7개, String(JSON)

공통 rev/t/state/stop_reason, state=RUN/STOP/BLOCKED. BF만 occupied/capacity 추가.

| 구역 | 실제 NodeId |
| --- | --- |
| IN | `ns=<idx>;s=Line.IN.Snapshot` |
| M1 | `ns=<idx>;s=Line.M1.Snapshot` |
| M2 | `ns=<idx>;s=Line.M2.Snapshot` |
| M3 | `ns=<idx>;s=Line.M3.Snapshot` |
| M4 | `ns=<idx>;s=Line.M4.Snapshot` |
| M5 | `ns=<idx>;s=Line.M5.Snapshot` |
| BF | `ns=<idx>;s=Line.BF.Snapshot` |

### 셀·키트별 재고 — 6개, Int32

| 셀/키트 | 실제 NodeId |
| --- | --- |
| S1/KIT-S1 | `ns=<idx>;s=Cells.S1.Kits.KIT-S1.Stock` |
| S2/KIT-S2 | `ns=<idx>;s=Cells.S2.Kits.KIT-S2.Stock` |
| S3/KIT-S3 | `ns=<idx>;s=Cells.S3.Kits.KIT-S3.Stock` |
| S4/KIT-S1 | `ns=<idx>;s=Cells.S4.Kits.KIT-S1.Stock` |
| S4/KIT-S2 | `ns=<idx>;s=Cells.S4.Kits.KIT-S2.Stock` |
| S4/KIT-S3 | `ns=<idx>;s=Cells.S4.Kits.KIT-S3.Stock` |

작업 최초 시작 시 사양의 사용량만큼 소비하며 NG 재작업 때 중복 소비하지 않는다. 기본 시험 정책은 음수를 허용하고 enforce-stock은 결품 대기한다. MQTT로는 기존 KIT_CONSUMED/KIT_SUPPLIED 사건의 stock을 보존한다. 재고 Snapshot 전용 새 MQTT 토픽은 현재 계약에 없으므로 임의로 추가하지 않는다.

## 6. 공정·설비 사건 버퍼

| 실제 NodeId | 타입 | 의미 |
| --- | --- | --- |
| `ns=<idx>;s=Events.RunId` | String | 서버 실행마다 새 UUID |
| `ns=<idx>;s=Events.LastSeq` | UInt32 | 마지막 공개 사건 순번, 초기 0 |
| `ns=<idx>;s=Events.Buffer` | String[] | 최근 256개 사건 JSON 문자열, 오래된 순 |

항목: `{seq,t,topic,body}`. topic은 ontrack/v1/을 제외한 상대 MQTT 토픽이다. Buffer를 먼저 갱신하고 LastSeq를 공개한다. 정식 DAS는 읽기 전후 RunId/LastSeq를 비교해 일관성을 확인하고 watermark 이하 사건만 처리한다. 상태와 달리 사건은 설비별 마지막 값만으로 복원하지 않는다.

| 사건 | body의 주요 필드 |
| --- | --- |
| BODY_REGISTERED | event_type, body_no, spec, plan_id, plan_seq |
| STEP | event_type, body_no, step_id, phase, result, ng_code |
| JUDGMENT | equip_id, event_type, body_no, result, ng_code |
| KIT_CONSUMED | equip_id, event_type, body_no, kit_code, stock |
| KIT_SUPPLIED | equip_id, event_type, kit_code, qty, stock |
| FAULT / RECOVER | equip_id, event_type, alarm_code |

KIT_SUPPLIED는 --supply 시연 공급 또는 KIT_SUPPLY COMPLETED 수신 성공 때 발생한다. task의 to_station을 셀로 매핑하고 kit_code/qty를 검증하며, 같은 task_id/COMPLETED는 한 번만 반영한다. [확인된 FMS 필드·재고 정책](kit-supply.md)을 따른다. 사건 형식과 Events.Buffer → DAS 경로는 유지한다.

DAS가 MQTT 발행 때 msg_id와 ts를 구성한다. 사건 msg_id는 UUIDv5(UUID(RunId), str(seq))로 안정적으로 생성한다. 파일 컨텍스트 커서/중복 제거/재접속 복구는 DAS 책임이다. 버퍼 초과는 gap으로 검출하며 무손실 영속 복구를 보장하지 않는다.

## 7. 서버 생존·선택 점검 값과 MQTT 발행 여부

| 실제 NodeId | 타입 | 의미 | DAS 처리 |
| --- | --- | --- | --- |
| `ns=<idx>;s=Server.Heartbeat` | UInt32 | 실제 1초마다 증가, 상한에서 순환 | 생존 판정에 사용. 별도 MQTT 토픽 추가 없음 |
| `ns=<idx>;s=Server.PreviewOnly` | Boolean | 미리보기=true, 정식 입력 실행=false | 선택 점검용. MQTT 발행하지 않음 |
| `ns=<idx>;s=Factory.OutCount` | UInt64 | 해당 가상 실행의 OUT 출고 수 | **선택 점검용. MQTT 발행하지 않음** |
| `ns=<idx>;s=Factory.SimTime` | Double | 시작 후 가상 경과 초 | **선택 점검용. MQTT 발행하지 않음** |

OutCount는 셀 조립 실적/실물 PLC 생산 수가 아니고 서버 재시작 시 새 실행으로 초기화된다. 실제 출고 처리는 기존 vehicle/event의 OUT END를 사용하므로 같은 완료를 별도로 중복 발행하지 않는다. SimTime은 실제 수집 시각/heartbeat가 아니며 배속 시 실제 시간과 다르다. 위 두 값은 주소표에서 '선택 점검, MQTT 매핑 없음'으로 적거나 DAS 필수 수집 대상에서 제외한다. 태그 변수 존재가 MQTT 신규 메시지 계약을 의미하지 않는다.

설비 19 + 구역 7 + 재고 6 + 사건 관리 3 + heartbeat 1 = 수집 변수 36개. 선택 점검 3개를 포함하면 39개다. 필드별 점검 노드를 더 읽을 필요는 없다. 시험용 ontrack-test/.../snapshot 전송은 정식 ontrack/v1/... 계약과 구분한다.

## 8. AGV별 MQTT 출력

기준정보 AGV-B01~B04(차체), AGV-P01~P02(부품), 총 6대. 클라이언트는 agv-sim-{agv_id}로 분리하고 토픽마다 해당 한 대의 정보만 출력한다.

| 토픽 | QoS | retained | 출력 |
| --- | --- | --- | --- |
| `uagv/v2/ontrack/{agv_id}/state` | **0** | false | 기본 1배에서 1초 + 변경 시 |
| `uagv/v2/ontrack/{agv_id}/connection` | **1** | true | ONLINE/OFFLINE, 비정상 단절 시 브로커 Last Will CONNECTIONBROKEN |

근거: [VDA 5050 v2.1.0 §6.2](https://www.vda.de/dam/jcr:f0c9c019-1506-4dee-998a-e92723fbf025/VDA5050-V2.1.0-2025-01.pdf)의 state QoS0/connection QoS1. AGV state 구현은 유지한다. interface.md §1의 전체 QoS1 문구에는 VDA 출력 예외가 필요하며 PM의 계약 수정 대상이다. 표준은 order/instantActions/factsheet/visualization도 QoS0으로 정하지만, 현재 FMS MQTT adapter는 QoS1 고정이므로 명령 발행의 표준 정합은 FMS 담당과 별도로 맞춘다. 이 문서 변경으로 FMS 코드를 바꾸거나 이미 정합됐다고 간주하지 않는다.

### state 필드

| 필드 | 의미 |
| --- | --- |
| headerId, timestamp | AGV·토픽별 메시지 순번, UTC Z 시각 |
| version, manufacturer, serialNumber | 2.1.0, ontrack, AGV ID |
| orderId, orderUpdateId | 수락한 주문 ID/갱신 버전 |
| lastNodeId, lastNodeSequenceId | 마지막 도착 노드/주문 내 순번 |
| nodeStates | 수행 중 노드 목록: nodeId, sequenceId, released |
| edgeStates | 수행 중 간선 목록: edgeId, sequenceId, released |
| driving, paused, operatingMode | 이동/일시정지, 현재 AUTOMATIC |
| agvPosition | x, y(m), theta(rad), mapId, positionInitialized |
| velocity | vx, vy(m/s), omega(rad/s) |
| loads | loadId, loadType(BODY 또는 KIT). 단일 화물 |
| batteryState | batteryCharge(%), charging |
| actionStates | actionId, actionType, actionStatus, 필요 시 resultDescription |
| errors | errorType, errorLevel, errorDescription, 필요 시 errorReferences |
| safetyState | eStop=NONE, fieldViolation=false 고정. 실제 안전 센서 측정 아님 |

명시적 pick/drop 주문의 loads.loadId는 액션 매개변수 loadId(차체 ID)다. 기존 위치 기반 취급 모드만 fms/task의 body_no, 없으면 orderId를 사용한다. 부품 AGV는 위치 기반 또는 HARD 액션 취급에서 KIT 화물을 보고한다. 생산의 KIT_SUPPLY 완료 수신은 KIT 계약 문서를 따른다. 주문 완료/취소 후 orderId는 유지하므로 nodeStates/edgeStates/driving/loads로 작업 상태를 판단한다. horizon 대기 중에는 미수행 nodeStates/edgeStates의 released=false를 보고하며 완료로 처리하지 않는다. actionStates는 HARD pick/drop의 WAITING/RUNNING/FINISHED/FAILED와 즉시 명령 결과를 함께 포함한다.

startPause는 일시정지, stopPause는 재개다. 통신 단절 감지 시 이동·취급을 동결하고 복귀만으로 기존 주문을 재개하지 않는다. 명시적 cancelOrder는 이동 중 다음 노드까지 RUNNING, 취소 완료 후 FINISHED로 보고하고 적재물은 유지한다. [즉시 명령 계약](agv-instant-actions.md)과 [주문 실행·통신 복귀 계약](agv-order-execution.md)을 따른다.

connection 본문: headerId, timestamp, version, manufacturer, serialNumber, connectionState. Last Will timestamp는 연결할 때 설정된 시각이며 실제 단절 시각이 아니다. 생산 계약의 msg_id/ts 대신 VDA의 headerId/timestamp/serialNumber를 사용한다.

## 9. 검증 범위와 Confluence 안내

이번 문서 이관 검증: `python -m unittest agv.test_node production.test_opcua_state -q` 27개 PASS(22.701초), 실패/건너뜀 0. 실제 생성 NodeId/문서 상대 링크/AGV state QoS0·connection/LWT QoS1을 추가 대조했다. 기능 코드는 변경하지 않았다.

- Stage3-2 전체 154개 로컬 테스트 PASS(당시 결과). Python/Mosquitto 실제 소켓 시험 포함. 팀 Node-RED/FMS/OnTrack 전체 연결은 미검증.
- 11/17 사용자의 개인 Node-RED 화면에서 Snapshot 읽기/객체 파싱, FAULT→RECOVER→KIT_SUPPLIED String[] 수신, S2 차량 상태 변화 확인. 이 결과를 팀 DAS 전체·자동 재접속·영속 커서 복구 성공으로 확대하지 않는다.
- Confluence 위쪽 초기 구상에 붙일 문구: **11/11 초기 구상, 현재 설계와 다름. 현행 출력 명세는 GitHub의 simulator-output.md를 따른다.**
- Confluence 페이지 자체 수정은 별도 접근이 필요하며, 이 GitHub 문서 작성으로 페이지가 변경된 것은 아니다.
