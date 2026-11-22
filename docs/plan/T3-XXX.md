# T3-XXX 대규모 부하 테스트 1/2: 계획 + 부하 발생기 + 현재 구조의 한계 측정

> 이슈 키는 아직 `T3-XXX`(번호 받으면 바꾼다). 이 파일은 PR이 머지되면 지운다(AGENTS §13).
> 표시: (측정) 직접 잰 값, (계산) 측정값으로 계산, (가정) 확인하지 않은 전제, (확인 필요) 코드·실행으로 아직 확인 못 함.

## 1. 목표

발표(11/24) 안정성 장표에 쓸 숫자를 만든다. 질문은 하나다.
"실제 대형 공장 규모에서 OnTrack 수집 경로(MQTT → `TrackingService.handle()` → DB)가 버티는가?"

- 이번(1/2): 계획, 부하 발생기(`tools/loadtest/`), **main 코드 그대로**의 한계 측정.
- 다음(2/2): 상태 저장 일괄화로 고친 뒤 같은 방법으로 다시 잰다(§9).
- backend·fms 코드는 이번에 바꾸지 않는다. 의존성·마이그레이션도 추가하지 않는다.

## 2. 배경 (작업 지시서에서 옮김)

- **기준선 (측정)**: 리허설 run2 기록 `C:\study\ontrack-evidence\2026-11-22-rehearsal\run2\mqtt.jsonl`, 앞 3,301초.
  - 평균 34.2건/s, 1초 최대 78건(몰림 2.3배), 상태 메시지 97.7%.
  - 기준 1단위 = 설비 21대(0.97 Hz) + 라인 7개(0.96 Hz) + AGV 6대(1.05 Hz) + 사건 0.80건/s.
  - 검산 (계산): 21×0.97 + 7×0.96 + 6×1.05 + 0.80 = 34.19건/s.
  - **최종 녹화본으로 다시 잰 값 (측정, 2026-11-22)**: 파일 `run2\mqtt.jsonl` 251,349줄, sha256 `3fafdee2…0a63099`(MANIFEST와 같음). 구간: 녹화 수신 시각 `03:52:45Z` ~ +3,301초(KST 12:52:45~13:47:46). 토픽별 건수를 셈.
    - 전체 116,498건 = 35.3건/s. FMS→AGV `uagv/.../order` 1,085건·`instantActions` 1건을 빼면 115,412건 = 35.0건/s.
    - 상태: 설비 21대(아래 목록) 약 1.0 Hz, 라인 7개 22,961건(0.99 Hz), AGV 6대 21,503건(1.09 Hz).
    - 사건: `fms/task` 914, `vehicle/event` 582, `equip/event` 74(JUDGMENT 53·KIT_CONSUMED 17·KIT_SUPPLIED 4), `fms/assignment` 37 → backend가 받는 사건 1,607건 = 0.49건/s. `order`까지 넣으면 0.82건/s.
    - 프롬프트의 사건 0.80건/s에는 backend가 구독하지 않는 `uagv/.../order`(FMS→AGV, 약 0.31~0.33건/s)가 들어 있다(사용자 확인 11/22). **발생기의 사건은 backend로 들어가는 0.49건/s를 쓴다.**
    - 전체 건/s 등 나머지는 사용자 지시대로 **프롬프트 숫자(34.2건/s)를 기준선으로 쓴다.** 상태 건수(110,339 vs 113,685)·전체 건수 차이의 원인은 **모름**.
    - 14:02 이후는 감시 스크립트 부하로 녹화 공백 가능성이 있어 쓰지 않는다.
- **상태 메시지 중 내용이 바뀐 것 (측정)**: 110,339건 중 2,656건(2.4%). 장비별 직전 메시지와 비교, `msg_id`·시각 필드 제외, AGV는 위치 x·y·각도와 1% 미만 배터리 변화 제외.
  - 종류별 바뀐 비율: 설비 0.9%, 라인 0.2%, AGV 9.6%.
- **현재 구조 (코드 확인)**: `TrackingService.handle()`은 `@Transactional` + `synchronized`이다. 메시지마다 상태 표 UPSERT 1회 + 커밋 1회를 한다(`saveEquipment`·`saveLine`·`saveAgv`). 바뀌지 않은 메시지도 같다.
- **목표 규모 (계산. 가정: 장비당 1 Hz, 몰림 2.3배 유지)**. 출처: HMGMA 공개 수치 — 로봇 850대+, AGV 약 300대(Bloomberg, IEEE Spectrum), 의장 로봇 300대+(AJC), AMR 200여 대(한국경제).
  - ×20 ≈ 684건/s (의장 공장 1곳 평균)
  - ×50 ≈ 1,710건/s (그 순간 최대)
  - ×100 ≈ 3,420건/s (공장 전체 순간 최대 약 2,620 + 여유)
- **합격 기준**
  - 지연(처리 시각 − 메시지 ts) p99 ≤ 1초 (정지 권고 판정·끊김 검사가 1초 주기)
  - 최대 지연 < 5초 (통신 끊김 판정선)
  - 10분 동안 지연이 자라지 않음 (처리율 ≥ 입력)
  - 거짓 COMM_LOST 0
  - 사건(QoS 1) 유실 0, 중복 0

## 3. 코드에서 확인한 것 (1단계 a~d)

### a. 기준정보와 모르는 ID 거부

- backend M8은 `MasterDataTrackingProvider`(M7 공용 조회 서비스)에서 기준정보를 읽는다. 시작할 때 `MASTER_DATA_DIR` 폴더의 JSON 16개를 읽고 `MasterDataValidator`로 검사한다. 틀리면 시작하지 않는다. `MASTER_DATA_LOAD_TO_DB=false`(기본, 리허설과 같음)면 메모리에만 둔다.
- ID 목록: 설비 = `equipment.equip_id`, AGV = `agvs.agv_id`, 라인 구역 = `routing`에서 BF까지(IN, M1~M5, BF).
- 모르는 ID: `MessageValidator.known()`이 `UNKNOWN_ID`로 거부한다. 거부할 때마다 `log.warn("메시지 거부 ...")`를 한 줄씩 찍는다(`TrackingService.handle()`). 그래서 **복제 장비를 기준정보에 넣지 않으면 거부 로그 자체가 병목이 된다.** 반드시 사본에 넣는다.
- **ID 형식 검사는 없다.** 정규식 검사 없음(`MessageValidator`, `MasterDataValidator` 확인). 길이 제한은 DB 열이다: `equipment_state.equip_id varchar(20)`, `agv_state.agv_id varchar(20)`, `line_state.zone_id varchar(10)`.
- `MasterDataValidator`가 보는 것: 필수 열, 키 중복, 참조(설비 → `zones.json`의 zone_id, AGV → home_station·charge_zone, 라우팅 zone → zones), 허용값(라우팅의 예/아니오, 간선 방향).
- **방법**: 부하 환경 전용 기준정보 사본을 만든다. 원본 `docs/design/master-data-loop`는 그대로 둔다. 사본은 저장소 밖(`C:\study\ontrack-evidence\<날짜>-loadtest\master-data-xN\`)에 만들고, backend만 `MASTER_DATA_DIR`로 사본을 본다. FMS·시뮬레이터는 원본을 본다.

### b. FMS와 정지 권고가 AGV 목록을 읽는 곳

- FMS: `fms.masterdata.adapter.MasterDataLoader`가 `--fms.master-data-dir`의 `agvs.json`을 읽는다. 모르는 AGV의 state는 `fleet.onReport()`가 false → `ignored++`만 하고 버린다(로그 없음, `FmsMqttHandler.onAgvState`).
  → FMS에는 **원본** 기준정보를 주면 복제 AGV는 배차에 끼지 않는다.
- 정지 권고(M9): `MasterDataAlertProvider`가 `agvs.json`에서 `agv_kind == 차체`인 것만 `bodyAgvIds`로 쓴다. `AgvWarmup`(차체 AGV마다 state를 한 번 받아야 판정 시작)도 이 목록이다. ETA 계산(`BfPickupEtaSource`, `LineStopMarginCalculator`)은 task의 `agvId`로만 AGV를 찾는다.
  → 사본의 복제 AGV는 `agv_kind = 부품`으로 둔다. 복제 AGV는 task가 없으므로 ETA에도 안 낀다.
- 그래도 backend가 모든 AGV를 도는 곳이 있다: `AgvStallJudge.judge()`가 1초마다 `store.allAgvs()` 전체를 본다. task가 없으면 후보가 아니라 경보는 안 생긴다. 도는 비용만 늘어난다(측정 대상).
- 기본 경보 `BasicAlertRules.onAgv`(배터리 낮음·통신 끊김)는 복제 AGV에도 적용된다. → 복제 AGV 배터리는 50~100%로 둔다(낮음 기준 20%). 통신 끊김은 그대로 세서 "복제 거짓 끊김"으로 따로 센다.

### c. FMS가 복제 설비 메시지를 받으면

- FMS 구독: `equip/+/status`, `equip/+/event`, `line/BF/status`(라인은 BF만), AGV state·connection 등(`FmsMqttHandler.start()`).
- `onEquipStatus`: **ID를 검사하지 않는다.** 메시지마다 `equips.put()` → `redirectFaultedCell()` → `afterChange()`(충전 주문 + 배차 한 바퀴)를 `synchronized` 안에서 한다. 경고 로그는 없다(로그 병목은 아님).
- **주의 1: FMS는 설비 ID의 첫 `-` 앞을 셀로 본다**(`zoneOf("S2-EQ1") = "S2"`). 셀 상태(`effectiveCell`)는 그 셀의 모든 설비 중 하나라도 FAULT면 고장, `current_body_no`가 있으면 점유로 본다. 접미사 복제 `S2-EQ1-L002`는 FMS에서 **진짜 S2 셀의 설비로 취급된다.**
  → 복제 설비는 **RUN/IDLE만** 보내고 `current_body_no`는 항상 null로 둔다. 그러면 고장·점유 판단은 바뀌지 않는다(코드 읽음, 실행 확인은 3단계).
- **주의 2: 비용**. `effectiveCell()`은 부를 때마다 `equips` 전체를 돈다. 복제 설비가 늘면 메시지 수 × 설비 수만큼 일이 는다(코드 읽음). FMS가 못 따라가면 진짜 공장의 배차가 늦어진다. 이것은 backend가 아니라 **FMS의 규모 한계**다. FMS CPU와 진짜 공장 사건을 같이 기록해 구분한다. 원인은 JFR로 확인한 것만 쓴다.
- `onEquipEvent`: 키트 이벤트만 쓰고 나머지는 무시한다. → 복제 사건은 `JUDGMENT`만 보낸다(키트 이벤트를 보내면 진짜 셀 재고가 바뀐다: backend `knownKitStock`은 설비의 zone_id로, FMS는 ID 앞부분으로 셀을 찾는다).
- 중복 기억: `seenMsgIds` 최대 10,000개(`SEEN_LIMIT`). 오래된 것부터 지운다.

### d. 코드 수정 없이 재는 방법

| 항목 | 방법 | 비고 |
| --- | --- | --- |
| 지연 | 1초마다 `equipment_state`·`line_state`·`agv_state`에서 `last_received_at − last_ts`를 읽는다. 직전 샘플 뒤 바뀐 행만 원시 CSV(gzip)로 남기고, 나중에 p50/p95/p99/최대를 계산 | `last_received_at`은 `handle()`이 잠금을 얻은 뒤의 시각이다. 즉 **대기열 + 처리 시작까지**. UPSERT·커밋 시간은 빠진다. 장비당 1 Hz라 거의 모든 메시지가 잡힌다(가정, 샘플 수를 같이 적음) |
| 진짜 장비 갱신 간격 최대 | 같은 샘플에서 진짜 장비(접미사 없음)의 `last_received_at` 변화 간격 | 1초 샘플이라 해상도 1초 |
| 처리율 | 위 샘플의 초당 갱신 행 수 + 지연 추세(처음 1분 vs 마지막 1분) | |
| 커밋/s | `pg_stat_database.xact_commit` 증가량(부하 DB만) | 샘플러 자신의 쿼리 1건/s 포함, 빼서 적음 |
| 샘플러 | `docker exec -i <db> psql ...` + `\watch 1` (Python DB 라이브러리를 새로 넣지 않는다) | |
| backend·FMS CPU | `Get-Process -Id`의 CPU 시간 차이를 1초마다(PowerShell) | 논리 16개 기준 % |
| DB·브로커 CPU | `docker stats`(스트리밍)를 파일로 | |
| JVM 힙 | `jstat -gc <pid> 1000` (JDK 21 기본 도구) | |
| 병목 근거 | `jcmd <pid> JFR.start duration=120s filename=...` (backend, 필요하면 FMS) | 코드 수정 없음 |
| 브로커 버림 | `$SYS/broker/publish/messages/dropped` 구독 + `docker logs`에서 "dropped" | `$SYS` 주기 기본값(10초) 확인 필요 |
| 거짓 COMM_LOST | `alert`(COMM_LOST) + `equipment_event`(to_state COMM_LOST)를 진짜/복제(접미사 `-L`)로 나눠 셈 | |
| 사건 유실·중복 | 따로 띄운 기록용 구독자(QoS 1)가 `vehicle/event`, `equip/+/event`, `fms/task`, `fms/assignment`의 msg_id를 저장 → DB `work_order_event`·`equip_event_message`·`fms_task_event`·`fms_task_assignment`의 msg_id와 대조. 발생기가 보낸 복제 사건 msg_id도 대조 | DB는 msg_id UNIQUE라 중복 행은 안 생긴다. "보낸 수 = 저장 수"로 본다 |
| 정지 권고 판정 주기 | `line_margin_sample`은 5초 칸마다 1행. 빠진 칸 수를 센다 | 판정 스레드(`alert-worker`)가 밀렸는지 보는 거친 지표. 정밀 값은 JFR |

코드에서 본 "측정 때 같이 볼 곳" (원인이라고 쓰지 않는다. 측정·JFR로 확인되면 보고서에 쓴다):
- `InMemoryDuplicateFilter`: msg_id를 10분 기억한다. 1만 번마다 전체를 훑어 지운다(`handle()`의 잠금 안). 입력이 많으면 기억 수가 늘어난다.
- `AlertWorker`: 단일 스레드, 대기열 상한 없음. 상태 알림(메시지마다)과 1초 판정이 같은 스레드를 쓴다.
- `RealtimeTrackingListener`: 화면이 없어도 메시지마다 불린다(AGV는 0.5초 제한).

## 4. 부하 환경 (3단계에서 띄움, "정리 끝" 뒤)

- 측정 전 `docker ps` (2026-11-22 "정리 끝" 직후): `wt73-redis-1`(redis:7.4, 127.0.0.1:6379)만 돌고 있음. 리허설 앱·감시 스크립트는 꺼짐, `sfaas3-team3-mqtt-1`·`db-1`은 stop. 측정 직전에 다시 기록한다.

개발·리허설용과 분리한다. `compose.yml`은 고치지 않는다.

| 구성 | 값 | 비고 |
| --- | --- | --- |
| DB | `docker run --name lt-db -p 5434:5432 postgres:17` | 비밀번호는 환경 변수, 커밋 금지 |
| 브로커 | `docker run --name lt-mqtt -p 1884:1883 -v <wt-loadtest>/infra/mosquitto/mosquitto.conf:/mosquitto/config/mosquitto.conf:ro eclipse-mosquitto:2.0.22` | |
| Redis (FMS 기록) | `docker run --name lt-redis -p 6380:6379 redis:7.4`, FMS `fms.journal.enabled=true`, `fms.journal.redis-url=redis://localhost:6380` (사용자 결정 11/22, 리허설과 같은 설정) | `wt73-redis-1`(6379)은 켜 둔 채 두고, 측정 때 켜져 있었다고 기록한다 |
| backend | main(4a44cff) jar. `SERVER_PORT=8081`, `DB_URL=...:5434/...`, `MQTT_URL=tcp://localhost:1884`, `MASTER_DATA_DIR=<사본>`, `MASTER_DATA_LOAD_TO_DB=false` | 리허설 backend가 8080을 쓰고 있으면 겹치지 않게 |
| FMS | main jar. `FMS_MQTT_URL=tcp://localhost:1884`, 원본 `master-data-loop`, traffic·journal은 리허설과 같게 | FMS는 웹 포트 없음 |
| 시뮬레이터 | `python -m agv` / `python -m production --output mqtt` `--port 1884`, 원본 `master-data-loop` | |
| 계획 | `C:\study\ontrack-evidence6-11-22-loadtest\plans\`: 리허설 36대(`PLAN-261122-01`, 증거 원본을 복사) + plan_id만 바꾼 복사본 `-11`, `-12`(각 36대). 아래 "차량 수" | 관리자 로그인은 **사용자가 직접 입력**. 비밀번호 파일은 열지 않는다 |
| 화면 | 띄우지 않는다 | |

- 리허설 커밋(c34f478)과 main(4a44cff)은 문서 커밋 1개 차이라 **main으로 진짜 공장을 띄운다**(리허설 커밋 따로 안 씀).
- jar 빌드: `gradlew bootJar`를 backend, fms 차례로 한 번에 하나씩. "정리 끝" 뒤에 한다.
- **한 환경에서 연속으로 잰다**(11/22 변경). 단계마다 새로 만들면 매번 계획 업로드(로그인)와 데움(첫 배정까지 10.4분)이 필요하다. 진짜 공장은 7단계 내내 계속 돈다.
  - 단계 사이: 발생기를 멈추고 60초 넘게 기다린다. 멈춘 복제 장비는 5초 뒤 한꺼번에 COMM_LOST가 된다. 이 묶음은 단계 구간 밖이라 "거짓 끊김"에 넣지 않고, 따로 적는다(끊김 판정이 대량 상태를 처리하는 모습). 이 묶음에서 **진짜 장비(복제 아님)의 COMM_LOST가 0인지**도 같이 확인한다(사용자 11/22).
  - 배율을 작은 것부터 올린다. 상태 표의 복제 행은 단계마다 늘어난다(앞 단계 행이 남는다). 보고서 한계에 적는다.
  - 거짓 끊김은 "그 단계에서 보내고 있는 장비"가 단계 구간 안(시작 10초 뒤부터)에서 COMM_LOST가 된 것만 센다.
  - **지연 계산 대상은 "그 단계에서 실제로 보내고 있는 장비"만**이다(사용자 11/22): 진짜 장비 전부 + 그 단계 발생기 `devices.csv`의 복제 장비(`analyze.py --devices`). 앞 단계에서 멈춘 복제 장비는 `last_ts`가 오래돼 지연이 크게 찍히므로 뺀다. 코드상 COMM_LOST 전환은 `last_received_at`을 그대로 두고(`EquipmentState.commLost`, `AgvStatus.withCommLost`), 샘플러는 최근 2초 안에 받은 행만 읽어 원래 섞이지 않는다. 그래도 한 번 더 거른다. 단위 테스트: `test_stopped_replica_is_left_out_of_latency`.
- **차량 수 (계산, run2 측정 기반)**
  - run2: 36대 등록이 0.0~81.1분(평균 간격 2.32분), 첫 AGV 배정 10.4분, 마지막 OUT END 115.5분 (측정, `mqtt.jsonl`의 BODY_REGISTERED·OUT END·첫 `fms/assignment`).
  - 필요한 시간: 첫 배정 10.4분 + 7단계 × 10분 + 단계 사이 6번 × 약 3분(가정) ≈ 98분. 한 단계 재측정 여유를 넣으면 약 120분.
  - 36대는 81.1분에 등록이 끝나 **모자란다.** 120분이면 약 53대(120 ÷ 2.32 + 1)가 필요하다. `-01` + `-11` = 72대 ≈ 165분(계산)이면 충분하다. `-12`는 예비(재측정이 늘면 발행).
  - 한 파일에는 plan_id 하나만 올릴 수 있다(`PlanCsvValidator`). 그래서 파일을 나눠 따로 올리고 발행한다. FMS(`TaskBoard.applyPlan`)와 생산 시뮬레이터(`factory.apply_plan`)는 plan_id별로 계획을 따로 들고 있어서, 다음 계획을 발행해도 앞 계획을 지우지 않는다(코드 읽음).
  - 주의: 생산 시뮬레이터는 투입 순서를 (우선순위, planned_start, seq, unit)로 정렬한다. 두 계획을 처음에 같이 발행하면 seq가 같은 차가 붙어 나와(예: -01 seq1, -11 seq1, -01 seq2 …) 리허설과 순서가 달라진다. **사용자 결정(11/22): `-01`과 `-11`을 처음에 같이 발행한다.** 로그인은 측정 시작 전 한 번. 진짜 공장은 배경 사건용이라 순서가 달라도 된다. 보고서 한계에 적는다. `-12`는 예비로만 둔다.
- 결과는 **backend와 FMS를 나눠** 기록한다. FMS가 먼저 느려지면 그것도 결과다(사용자 11/22).
- 시작 조건: 사용자가 "영상 끝"이라고 한 뒤(11/22 시연 영상 촬영 중에는 docker·측정 안 함).

## 5. 부하 발생기 설계 (`tools/loadtest/`, 2단계)

- Python 3.11, `paho-mqtt==2.2.0`(재생기와 같은 라이브러리·버전). 새 의존성 없음.
- **배속 금지**: 장비를 복제한다. 한 장비는 초당 1건 근처만 보낸다. `ts`는 보내는 순간, `msg_id`는 매번 새 UUID.
- **ID 복제 규칙 (사용자 결정 11/22)**: `LT<단위 번호 3자리>-<원래 ID>`. 단위 번호는 2~N(1은 진짜 공장). 예: `LT002-S2-EQ1`, `LT100-AGV-B01`, 라인 몫은 `LT002-LS-BF`. 최장 `LT100-AGV-B01` = 13자 ≤ 20.
  - 첫 `-` 앞(`LT002`)이 기준정보의 셀·구역 이름과 겹치지 않게 해서, FMS가 첫 `-` 앞을 셀로 읽는 문제(§3 c 주의 1)를 아예 피한다. 단위 테스트로 확인한다.
  - 진짜/복제 구분: ID가 `LT`+숫자 3자리+`-`로 시작하면 복제.
- **복제 단위 1개의 구성** (기준 1단위와 같은 건수)
  - 설비 21대: run2에서 status를 보낸 21대 그대로(측정): `IN-EQ1, M1-EQ1, M2-EQ1, M3-EQ1, M3-EQ2, M4-EQ1, M5-EQ1, BF-EQ1, S1-EQ1, S1-EQ2, S2-EQ1, S2-EQ2, S3-EQ1, S3-EQ2, S4-EQ1, S4-EQ2, Q1-EQ1, Q2-EQ1, Q3-EQ1, CHA-EQ1, CHB-EQ1`. 기준정보 23대 중 `S1-PLC1`·`Q-CV1`(설비 DAS 전용)은 run2에 없었다. 충전기 복제는 원본처럼 `equip_type = 충전기`라 backend 통신 끊김 감시에서 빠진다(원본과 같은 조건).
  - 라인 7개 몫: **설비 status 7개로 대신 보낸다(사용자 결정 11/22, Q1).** ID `LT###-LS-<zone>`. 차이는 보고서 한계에 적는다.
  - AGV 6대.
  - 사건 0.49건/s: `equip/{복제 설비}/event` `JUDGMENT`(QoS 1, retained 아님), 푸아송 간격. 충전기 복제는 사건을 보내지 않는다.
    - 한계: 진짜 사건은 `fms/task`(0.28)·`vehicle/event`(0.18)가 대부분이고 저장 표도 다르다. 복제 사건은 `equip_event_message` 1행만 쓴다. 보고서 한계에 적는다.
- **발행 규칙 (interface.md 그대로)**
  - `equip/{id}/status`: QoS 1, retained, 주기 1/0.97초
  - 라인 몫(설비 status 모양): QoS 1, retained, 주기 1/0.96초
  - `uagv/v2/ontrack/{id}/state`: QoS 0, retained 아님, 주기 1/1.05초 (AGV 시뮬레이터와 같음)
  - 장비마다 시작 위상을 0~1초에서 무작위로 둔다(몰림 없이 고르게. 몰림은 배율 단계로 표현: ×50 = ×20의 순간 최대)
- **내용 변화 (측정 비율)**: 메시지마다 확률로 바꾼다. 설비 0.9%(RUN↔IDLE, 다른 필드 고정), 라인 몫 0.2%, AGV 9.6%(`driving`·`lastNodeId`·배터리 1% 이상 중 하나). AGV 위치는 주행 중이면 매번 조금 움직인다(비교에서 뺀 필드).
- **복제 장비 안전 규칙** (진짜 공장 판정을 바꾸지 않게, §3 b·c 근거)
  - ID 첫 부분이 셀·구역과 겹치지 않으므로 FMS 셀 판단에는 안 낀다. 그래도 설비는 RUN/IDLE만, `current_body_no`·`alarm_code`는 null(고장 경보·이력이 섞이지 않게).
  - AGV 배터리 50~100%, `orderId` 없음, `nodeStates`·`edgeStates`는 빈 배열.
  - 사건은 JUDGMENT만(키트 이벤트 금지). `body_no`는 가짜 `LT-L###-######`.
- **기준정보 사본 생성** (`make_master_copy`)
  - 원본 폴더를 통째로 복사하고 세 시트에만 행을 더한다. 복제할 설비 목록은 위 21대(코드에 상수 + 테스트).
  - `zones.json`: 구역 `LT`(부하 시험) 1행. 라우팅에는 안 넣는다(라인·셀이 아니게). zone_type은 셀이 아닌 기존 값 복사.
  - `equipment.json`: 복제 설비, zone_id = `LT`(backend의 셀별 설비 목록 `cellEquipments`에 안 끼게).
  - `agvs.json`: 복제 AGV, `agv_kind = 부품`, 나머지 열은 원본 부품 AGV 행 복사.
  - 원본 폴더는 읽기만 한다(테스트로 확인).
- **실측 기록**: 초마다 보낸 건수(종류별), 목표 건수, 발행 지연(예정 시각 대비 늦음)을 CSV로 남긴다. 단계 평균이 목표의 98% 미만이거나, 1초 값이 목표의 90% 미만인 초가 5%를 넘으면 그 단계는 **무효**로 표시한다.
- **처리량**: 프로세스 여러 개(`--workers`)로 장비를 나눠 보낸다. 프로세스마다 client_id를 다르게 한다(`loadgen-<n>`). 실제로 낼 수 있는 최대치는 3단계 전에 측정.
- **사건 msg_id 기록**: 보낸 복제 사건 msg_id를 파일로 남긴다(유실 대조용).
- **기록용 구독자** (`recorder`): 진짜 공장 사건 토픽을 QoS 1로 받아 msg_id·ts·수신 시각을 JSONL로 남긴다.
- **단위 테스트** (`python -m unittest discover -s tools/loadtest -v`)
  - ID 복제 규칙: 형식, 길이 ≤ 20, 중복 없음, 단위 1은 복제 안 함, 범위 밖(N<1, N>999) 거부, **첫 `-` 앞이 기준정보의 셀·구역(및 원본 ID 첫 부분)과 겹치지 않음**.
  - 발행 주기: 가짜 시계로 60초 돌렸을 때 장비별 건수, 전체 건/s가 목표 ±2% 안. 같은 장비가 1초에 2건 이상 안 보냄.
  - payload: backend `MessageValidator`가 요구하는 필수 필드가 다 있음, ts가 시간대 포함 ISO 8601, msg_id 매번 다름, QoS·retained가 표와 같음.
  - 안전 규칙: 복제 설비 state는 RUN/IDLE만, body_no null, AGV 배터리 ≥ 50.
  - 기준정보 사본: 행 수, 원본 폴더 안 바뀜(해시 비교), 복제 ID 참조가 모두 있음(zone LT, home_station), `S1-PLC1`·`Q-CV1` 복제 없음, 같은 입력 두 번 = 같은 결과.

## 6. 측정 절차 (3단계, "정리 끝" 뒤)

- 단계: ×1, ×10, ×20, ×50, ×100 (전체 건수 기준. 진짜 공장 ×1 + 복제 N−1단위).
- 단계마다 10분(시간이 모자라면 5분, 보고서에 적음). ×50은 3회 반복해 중앙값.
- 순서: DB·브로커 새로 → backend → FMS → 시뮬레이터 → 계획 업로드(사용자 로그인) → 진짜 공장 안정(AGV 첫 배정) 확인 → 측정기·기록 구독자 시작 → 발생기 시작 → 10분 → 멈춤 → 정리 기록.
- 처음 1분은 데움 구간으로 따로 표시한다(지연 추세 비교에 씀).
- 처음으로 기준을 넘는 단계에서 JFR 120초를 뜬다. 병목 근거는 JFR에서 본 것만 쓴다.
- 결과 원시 파일: `C:\study\ontrack-evidence\<날짜>-loadtest\x<N>[-r<k>]\`.

단계마다 기록할 것: 입력 건/s(발생기 실측), 지연 p50/p95/p99/최대, 처음 1분 대비 마지막 1분 지연, 진짜 장비 갱신 간격 최대, 커밋/s, backend·FMS·DB CPU, JVM 힙, 브로커 버린 수, 거짓 COMM_LOST(진짜·복제), 진짜 공장 사건 msg_id ↔ DB 대조, 정지 권고 5초 칸 빠짐 수.

## 7. 결과물

1. 이 파일 (커밋)
2. `tools/loadtest/` 발생기·사본 생성·기록 구독자·README·unittest (커밋)
3. 원시 결과: `C:\study\ontrack-evidence\<날짜>-loadtest\` (저장소 밖)
4. 보고서 `C:\study\T3-loadtest-report.md`: 결과가 나오는 대로 채운다.
   - 표: 배율 | 입력 건/s | p99 지연 | 최대 지연 | 지연 증가 | 커밋/s | 거짓 끊김 | 유실 (개선 전 열만)
   - 그래프용 CSV(배율, p50, p99, 최대). 그림은 안 만든다.
   - 세 줄 요약, 목표 규모 근거·출처, PC 사양, 한계(PC 한 대, 화면·WebSocket 제외, 발생기·앱·DB가 같은 PC)

## 8. 순서와 진행 상황

| # | 일 | 상태 |
| --- | --- | --- |
| 1 | 워크트리 `C:\study\wt-loadtest` (origin/main 4a44cff, upstream 없음) | 끝 |
| 2 | 코드 확인 a~d, 이 계획 파일 | 끝 (사용자 OK 11/22) |
| 3 | 발생기 테스트 먼저(실패 확인) → 구현 → README | 끝 (`loadgen.py`, 69개 unittest 통과) |
| 4 | 기준정보 사본 생성 + 테스트 | 끝 (`master_copy.py`) |
| 5 | 기록 구독자, 측정 스크립트(psql 샘플러, CPU·힙) | 끝 (`recorder.py`, `sampler.py`, `analyze.py`, `measure_proc.ps1`). 브로커·DB에 붙여 보는 것은 7번에서 |
| 6 | 최종 녹화본으로 기준선 다시 재기, 21대 구성 확인 | 끝 (§2, §5) |
| 7 | ("영상 끝" 뒤) jar 빌드, 부하 환경, 발생기 최대 처리량 | 대기 (사용자가 시연 영상 촬영 중) |
| 8 | ("영상 끝" 뒤) ×1 → ×10 → ×20 → ×50(3회) → ×100 측정, 보고서 `C:\study\T3-loadtest-report.md` 채우기 (뼈대 만듦) | 대기 |

PC (측정, 2026-11-22 확인): Intel Core i7-13620H, 물리 10코어 / 논리 16, RAM 31.7 GB, NVMe SSD 512 GB(Samsung MZVL8512HELU), Windows 11 Pro. DB·브로커는 Docker Desktop 컨테이너(디스크는 같은 NVMe 위의 가상 디스크, 가정).

## 9. 다음 단계 설계 (이번에는 하지 않는다)

### 2/2 상태 저장 일괄화

- 상태 표 쓰기(`handle`의 `saveEquipment`·`saveLine`·`saveAgv`, `checkCommLost`의 같은 저장)를 "메모리 갱신 + 바뀐 장비 표시"로 바꾼다.
- 1초마다 표시된 장비만 `batchUpdate` 한 번(트랜잭션 1개)으로 저장한다.
- 상태 이력(`equipment_event`, 바뀔 때만)과 사건(QoS 1: `vehicle/event`, `equip/event`, `fms/*`)은 지금처럼 즉시·건별 저장, 커밋 뒤 ack.
- 공유 상태(바뀐 장비 표시)는 `ConcurrentHashMap`(AGENTS §5).
- `synchronized`는 `@Transactional` 커밋 전에 풀린다. 그래서 일괄 UPSERT는 **더 새 값일 때만 덮는다**(`WHERE excluded.last_ts >= 표.last_ts` 같은 조건, 확인 필요).
- 원자성이 바뀌는 지점: 이력은 즉시, 상태 표는 최대 1초 뒤. 재시작 복구(D-043)는 상태 표를 읽으므로 최대 1초 옛 값으로 복구될 수 있다. 결정 기록(`docs/sdd/` 또는 ADR)으로 남긴다.
- 테스트: 정상, 같은 메시지 두 번, 역순 도착, 일괄 저장 실패 시 다음 주기 재시도, 정상 종료 때 남은 값 저장, 재시작 복구·통신 끊김 판정이 그대로인지.
- 측정: 이번과 같은 발생기·단계·지표로 "개선 후" 열을 채운다.

### 3 재시작 복구 SQL

- 복구 때 표 전체를 읽는 쿼리 3개: `work_order_event ORDER BY id` 전체, `equipment_event`·`equip_event_message`의 `row_number()` 설비별 최근 20개.
- 0·30·365일치 합성 이력으로 복구 시간 + `EXPLAIN (ANALYZE, BUFFERS)`.
- 개선안: 최근 N개는 `LATERAL + LIMIT`. 차량은 미완료 차량만. 단, msg_id 중복 기억은 재전송 창(60초 + 여유) 안의 것이면 완료 차량 것도 채운다.
- 인덱스는 실험 DB에서만 재고, 마이그레이션은 변경안으로만 낸다(AGENTS §6·§10).

## 10. 사용자 결정 (11/22)

- **"영상 끝" 뒤로는 묻지 않고 추천안으로 정해 끝까지 진행한다.** 정한 것은 이 파일과 보고서에 이유와 함께 적는다. 멈추고 묻는 것: 관리자 로그인, main·다른 워크트리 변경, 부하 환경이 아닌 DB·컨테이너·볼륨 삭제·정지, push·PR.

- 계획 OK.
- Q1 라인 7개 몫: 설비 status로 대신 보낸다. 보고서 한계에 적는다.
- Q2 FMS 기록: 리허설과 같게 켜고, `redis:7.4`를 6380으로 따로 띄운다.
- `wt73-redis-1`: 켜 둔 채 두고, 측정 때 켜져 있었다고 기록한다.
- 이슈 번호: 아직 없음. 정해질 때까지 `T3-XXX`.
- 복제 ID: 첫 `-` 앞이 실제 셀·구역 이름이 아니게(`LT###-...`), 20자 이내.
- 사건 기준: backend로 들어가는 0.49건/s.
- 관리자 로그인은 사용자가 직접 입력, 계획 CSV 위치는 사용자가 알려 줌.
