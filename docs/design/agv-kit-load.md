# AGV KIT 화물 지원

2026-11-18. AGV base/horizon·액션 PR #89에 이어 BODY 외 KIT 화물을 지원한다. 이 PR은 #89 머지 후 main 기준으로 전환했다. FMS/생산 코드는 이 변경에 포함하지 않는다.

- 명시적 HARD pick의 loadType은 BODY 또는 KIT. loadId는 해당 운송 화물 ID다.
- 단일 화물만 보유한다. KIT 여러 개의 종류·수량을 loads에 별도 필드로 추가하지 않는다. kit_code/qty는 FMS task 계약에서 관리한다.
- drop의 loadType은 선택 사항이며 지정하면 실제 적재 타입과 일치해야 한다. 잘못된 ID/type은 FAILED, 기존 화물 보존.
- pick 완료 State의 loads는 [{loadId, loadType:KIT}], drop 완료는 []. 취소·단절·복귀 장벽에서도 적재 타입을 보존한다.
- 현재 FMS #86의 노드 액션 없는 주문은 기존 기본 auto 모드로 사용한다. 부품 AGV의 위치 기반 적재도 KIT로 보고하며 loadId는 body_no를 알면 그 값, 없으면 orderId다. FMS KIT 작업의 body_no는 null이므로 기본 loadId는 task_id/orderId다.
- 새 FMS 명시적 pick/drop 연동은 --handling-mode explicit을 쓴다. KIT 적재물 ID와 task의 kit_code/qty 연결은 FMS 책임이다.

부품 AGV는 기준정보 AGV-P01/P02, 키트 적재 ST-KT/D_KT에서 셀 남쪽 도킹 ST-S1-S~ST-S4-S/D_S1S~D_S4S로 이동한다. 경로 선택·배정은 FMS가 한다. 생산의 KIT_SUPPLY 완료 수신·재고 사건은 별도 PR로 반영한다.

검증: 신규 KIT 2개 시험은 구현 전 실패를 확인했다. 이후 legacy 부품 주문과 잘못된 drop 타입 시험을 추가했다. `python -B -m unittest discover -s simulators/agv -t simulators -q`: **94개 PASS, 9.930초**, 실패/건너뜀 0. BODY 회귀와 실제 로컬 MQTT 5개 포함. 실제 Java FMS #86과 공동 통합은 미실행이다.

#89·#91·#93·#95가 반영된 main(87682a0)에 맞춘 뒤 전체 `python -B -m unittest discover -s simulators -q` **215개 PASS, 62.756초**, 실패/건너뜀 0을 확인했다. KIT diff만 남기고 base를 main으로 전환했다.
