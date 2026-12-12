# #1 OnTrack 수집 처리 개선 (A 단계) 계획

> 이슈: 개인 저장소 GitHub 이슈 `#1`. 파일: `docs/plan/1-ingest-reliability.md`. PR이 모두 머지되면 지운다(AGENTS §13).
> 이슈·브랜치·커밋 규칙(사용자 지시, AGENTS §12를 사용자가 고치기 전까지): 이슈는 Jira가 아니라 개인 저장소 GitHub 이슈. 브랜치 `docs/<번호>-설명`, `feat/<번호>-설명`, `fix/<번호>-설명`. 커밋 `feat: #<번호> ...`. PR 본문 `Closes #<번호>`.
> 승인: 2026-12-04 사용자 승인(아래 세 가지 수정 조건부, 이 판에서 반영). D0·D3·D8·D9는 확정. 나머지 결정은 추천안을 따르되 PR마다 구현 전에 해당 결정을 다시 보여 준다.
> PR2 승인: 2026-12-09 사용자 승인. D30~D39 확정, D1·D2·D7 확정. PR2 절의 줄 번호 기준은 `ee40f32`.
> 표시: (측정) 직접 잰 값, (코드 파일:줄) 코드에서 읽음, (가정) 확인 안 한 전제, 확인 필요 = 코드·실행으로 아직 확인 못 함.
> 줄 번호 기준: `main` = `c325678`. Paho는 1.2.5 원본, Mosquitto는 2.0.22 원본.
> 이 문서는 계획이다. 제품 코드, 마이그레이션, build.gradle, compose.yml, mosquitto.conf는 바꾸지 않았다. 필요한 변경은 "변경안"으로만 적는다.

**이 저장소에서 일하는 규칙 (사용자 지시, AGENTS.md와 다른 부분. 새 대화는 이것부터 읽는다)**
- 이슈는 Jira가 아니라 개인 저장소 GitHub 이슈. 브랜치 `feat/<이슈번호>-짧은설명`(`fix/`, `docs/`), 커밋 `feat: #<이슈번호> ...`, PR 본문 `Closes #<이슈번호>`.
- 커밋, PR, 이슈에 Claude 표시(Co-Authored-By, Generated with 등)를 넣지 않는다.
- 커밋, push, 이슈 생성, PR 생성은 사용자가 하라고 할 때만 한다.
- 히스토리를 고치지 않는다(rebase, amend, force push 금지).
- `build.gradle` 의존성, `compose.yml`, `infra/` 설정, 마이그레이션은 변경안만 보여 주고 사용자가 승인하면 반영한다. 이미 있는 마이그레이션 파일은 고치지 않는다.
- 비밀값, `.env`를 읽거나 출력하지 않는다.
- 숫자는 측정한 값만 쓰고, 측정/계산/가정을 구분해 적는다. 확인하지 못한 것은 "확인 필요".
- 작업 하나 = 대화 하나. 이 파일의 진행 상황 표를 보고 이어 간다.

## 0. 목표와 근거

목표 두 가지.

1. ×20 부하에서 수집이 밀리지 않게 한다. 지금 처리량은 약 270~300건/s에서 멈춘다(측정, `docs/measure/loadtest-baseline.md` §1).
2. 사건(QoS 1)이 조용히 사라지지 않게 한다. DB에 없는 사건은 브로커에 남거나, 남지 못하면 반드시 기록된다.

근거가 된 측정.

| 사실 | 출처 |
| --- | --- |
| 메시지 처리 스레드 네이티브 샘플 84%가 `PgConnection.commit`, 잠금 대기 0건 | (측정) `loadtest-baseline.md` §4 |
| Mosquitto 2.0.22는 느린 수신자에게 보낼 QoS 1 패킷을 버리고도 inflight로 남긴다. 다시 연결할 때까지 다시 보내지 않는다 | (측정) `loadtest-missing-events.md` §9 재현 A, (코드 `lib/packet_mosq.c:156-168`, `src/database.c:831-856`) |
| `agv_state.order_id`는 varchar(40), `fms_task.task_id`는 varchar(64)다. 41자 order id에서 저장 실패 261줄 | (코드 `V2__create_tracking.sql:142`, `V5__create_fms_task.sql:13`), (측정) `loadtest-missing-events.md` §11 |
| 저장이 실패해도 메모리는 이미 바뀌어 있다 | (코드 `TrackingService.java:273-278`), D-041 남은 문제(`docs/sdd/T3-8-walking-skeleton/decision.md:574`) |
| 재시작 복구는 DB의 `last_received_at`을 쓰지 않고 복구 시각으로 덮는다 | (코드 `EquipmentTracker.java:72-75`, `LineTracker.java:46-51`, `AgvTracker.java:69-75`), D-043(`decision.md:600`) |

정한 방향(사용자 결정, 이 계획의 전제).

- **상태**(설비·라인·AGV 현재값): 메모리가 원본이다. 바뀐 장비만 모았다가 주기적으로 한 번에 커밋한다.
- **사건**(차량 이벤트, 설비 이벤트, `fms/task`, `fms/assignment`): DB가 원본이다. 순서는 **DB 커밋 → 메모리 → 화면 알림 → 중복 기억 → 브로커 응답(PUBACK)**.

---

## 1. 지금 구조 (c325678)

### 1.1 메시지 한 건이 지나가는 길

```
브로커 ─TCP→ Paho 수신 스레드 ─(대기열 10)→ Paho 콜백 스레드 1개
  → PahoMessageSubscriber.messageArrived      (PahoMessageSubscriber.java:79-86)
  → TrackingRunner.onMessage                   (TrackingRunner.java:184-190)
  → TrackingService.handle  @Transactional + synchronized   (TrackingService.java:138-162)
  → (프록시가 커밋) → messageArrived 반환 → Paho가 PUBACK  (CommsCallback.java:417-423)
```

- 콜백 스레드는 하나다. 모든 토픽(상태·사건)이 이 한 줄로 처리된다 (코드 `CommsCallback.java` run 루프), (측정) JFR 스레드 `MQTT Call: ontrack-1`.
- Paho 안쪽 대기열은 10건이다. 차면 소켓 읽기를 멈춘다 (코드 `CommsCallback.java:52`, `:360-364`). 그러면 브로커 쪽 보낼 대기열이 쌓이고, 한도를 넘으면 브로커가 버린다 (코드 `lib/packet_mosq.c:156-168`).
- 구독 QoS: 상태 토픽은 0, 사건 토픽은 1 (코드 `application.yml:43,46`, `TrackingRunner.java:44-48`), 계약 `interface.md:35`.
- 지속 세션(`cleanSession=false`), 자동 재연결, MQTT 3.1.1, 클라이언트 저장소는 메모리 (코드 `PahoMessageSubscriber.java:61,98-100`).
- 구독자가 핸들러에 넘기는 것은 `(topic, payload)` 문자열뿐이다. 패킷 id와 QoS는 넘기지 않는다 (코드 `PahoMessageSubscriber.java:56,82`).

### 1.2 `handle()` 안의 순서

| 순서 | 일 | 위치 |
| --- | --- | --- |
| 1 | 파싱 | `TrackingService.java:141` |
| 2 | 검사(필수 필드, 모르는 ID, 배터리 범위). **문자열 길이는 보지 않는다** | `:142`, `MessageValidator.java` (길이 검사 없음, 범위 검사는 `:49,:138`뿐) |
| 3 | 수신 시각 = 서버 시계 | `:143` |
| 4 | 미래 시각 거부(5초) | `:145`, `:63` |
| 5 | **중복 기억에 먼저 기록**(`firstTime`, 10분) | `:146`, `:72` |
| 6 | `apply`: 메모리 반영 → DB SQL → 화면·경보 알림 | `:149`, `:244-305` |
| 7 | 메서드 반환 → `synchronized` 풀림 → 프록시가 커밋 | `:138-139` |

`apply`의 메시지 종류별 처리 (코드 `TrackingService.java:244-305`).

| 종류 | QoS | 메모리 | DB | 알림 |
| --- | --- | --- | --- | --- |
| 설비 status | 0 | `equipments.apply` | `saveEquipment`(상태 UPSERT + 바뀌면 `equipment_event`) | 예 |
| 설비 data | 0 | 메모리만 | 없음 | 예 |
| 라인 status | 0 | `lines.apply` | `saveLine` | 예 |
| AGV state | 0 | `agvs.apply` (`:275`) | `saveAgv` (`:276`) | 예 (`:277`) |
| 설비 event | 1 | `equipReports.applyEvent` | `saveEquipEvent`(msg_id UNIQUE, RETURNING) | 예 + 키트 재고는 커밋 뒤(`:312-330`) |
| 차량 event | 1 | `vehicles.apply` | `saveVehicle`(표 3개) | 예 |
| `fms/task` | 1 | `tasks.apply`(revision 작거나 같으면 무시) | `saveTask`(`WHERE revision <`) | 예 |
| `fms/assignment` | 1 | 배정 반영 | `saveAssignment`(msg_id ON CONFLICT) | 예 |

### 1.3 트랜잭션 경계와 그 결과

- 메시지 1건 = 트랜잭션 1개 = 커밋 1번이다. D-041에서 정했다(`decision.md:563-574`). 상태 메시지도 매번 커밋한다. 이것이 처리량 한계의 자리다 (측정, JFR 84% commit).
- `synchronized`는 커밋 전에 풀린다 (코드 `TrackingService.java:138-139`: 프록시가 메서드 밖에서 커밋). 두 메시지의 커밋 순서가 처리 순서와 다를 수 있다(가정, 시험으로 재현 안 함).
- 통신 끊김 판정도 따로 트랜잭션을 열고 상태 표를 저장한다 (코드 `TrackingService.java:176-192`, 1초 타이머 `TrackingRunner.java:86-87`).

### 1.4 저장이 실패하면

1. SQL 예외 → 트랜잭션 롤백. 메모리는 이미 바뀌었다(순서 6). 화면 알림도 이미 나갔다 (코드 `TrackingService.java:273-278`, `notifyChange :345-357`).
2. 중복 기억에는 이미 기록됐다(순서 5). 같은 msg_id가 다시 오면 DUPLICATE로 버린다 (코드 `:146-147`).
3. 예외는 `TrackingRunner.onMessage`가 잡아 ERROR 로그 `메시지 저장 실패 topic=...`만 남긴다. msg_id는 로그에 없다 (코드 `TrackingRunner.java:187-189`).
4. `messageArrived`가 정상 반환하므로 Paho가 PUBACK을 보낸다 (코드 `CommsCallback.java:417-423`). 브로커는 그 사건을 지운다.
5. 결과: 사건은 DB에도 브로커에도 없다. 상태(QoS 0)는 1초 뒤 다음 메시지로 메모리가 다시 맞춰지지만 DB는 다음 성공 때까지 옛 값이다.

### 1.5 브로커 응답(PUBACK) 시점

- 성공: DB 커밋 → `messageArrived` 반환 → PUBACK. 즉 **성공 때는 이미 "커밋 뒤 응답"이다** (코드 `TrackingRunner.java:186`, `CommsCallback.java:417-423`).
- 실패: 커밋 없이 PUBACK (1.4).
- 수동 응답 API는 Paho 1.2.5에 있다: `MqttClient.setManualAcks(boolean)` (코드 `MqttClient.java:685`), `MqttClient.messageArrivedComplete(int messageId, int qos)` (코드 `MqttClient.java:689`). QoS 1이면 `MqttPubAck`를 보낸다 (코드 `CommsCallback.java:433-444`). 의존성은 `build.gradle:31` `org.eclipse.paho.client.mqttv3:1.2.5`. 지금 코드는 쓰지 않는다.

### 1.6 재시작 복구가 읽는 것

순서: 복구 → 재동기화 준비 → 1초 판정 타이머 → 구독 (코드 `TrackingRunner.java:80-102`). 복구는 `@Transactional(readOnly = true)` (코드 `TrackingService.java:201-226`).

| 읽는 것 | SQL 위치 | 메모리에 넣는 방법 |
| --- | --- | --- |
| `equipment_state` 전부, `equipment_event` 설비별 최근 20 | `JdbcTrackingRepository.java:186-201` | 상태 그대로. **수신 시각은 복구 시각** (`EquipmentTracker.java:72-75`) |
| `line_state` 전부 | `:202-209` | 같음 (`LineTracker.java:46-51`) |
| `agv_state` 전부 | `:210`, `:248-266` | 같음 (`AgvTracker.java:69-75`). 남은 노드 수는 저장 안 함 → 모름(D-064) |
| `work_order_event` 전부(id 순) | `:211-225` | 실시간과 같은 코드로 다시 적용 + msg_id를 중복 기억에 |
| `equip_event_message` 설비별 최근 20, 키트 최신 | `:395-437` | 목록 + msg_id 중복 기억 |
| `fms_task` 안 끝난 것 + 끝난 지 보관 시간 안, 배정 | `:326-345` | task·배정 + msg_id 중복 기억 |

- 복구 중에는 알림을 보내지 않는다(D-044, `decision.md:608-619`).
- 그래서 상태 표에서 복구가 실제로 쓰는 칸은 "상태 값과 누적 시간"이다. `last_received_at`은 쓰지 않는다 (코드 위 세 tracker).

### 1.7 상태 표를 읽는 곳

- 제품 코드에서 `equipment_state`·`line_state`·`agv_state`를 읽는 곳은 복구 `loadAll`뿐이다 (코드 `git grep 'FROM equipment_state|line_state|agv_state'` → `JdbcTrackingRepository.java:187,202,210`만).
- 화면 REST·WebSocket은 `TrackingQueryService` → `TrackingService` → 메모리를 읽는다 (코드 `TrackingQueryService.java:30-32`, `RealtimeTrackingListener.java:47-62`).
- 부하 측정 도구 `tools/loadtest/sampler.py:29-33`가 상태 표의 `last_received_at`을 읽는다. 기준선의 상태 지연은 이것으로 쟀다 (측정 방법, `loadtest-baseline.md` §2 주석).

---

## 2. PR 목록과 순서

| 순서 | PR | 한 줄 | 마이그레이션 |
| --- | --- | --- | --- |
| 1 | PR1 | `agv_state.order_id` 길이 버그 | 변경안 V11(사람이 반영) |
| 2 | PR4 (4-a → 4-b → 4-c, D17) | 처리 결과 카운터·요약 로그·로그 식별자 / 상태 지연 히스토그램 / 브로커 dropped 감시 | 없음 |
| 3 | 눈금 맞추기 측정 | PR4만 들어간 상태에서 ×1·×10 짧게. 앱 히스토그램 vs DB 방식 상태 지연 비교 | - |
| 4 | PR2 (2-a → 2-b → 2-c → 2-d) | 상태는 메모리 원본 + 바뀐 것만 주기 일괄 저장 | 없음(확인함, PR2 "스키마 변경") |
| 5 | 재측정 1 | 처리량·지연 비교 + 사건 연결 분리 판단(3장 "재측정 1") | - |
| 6 | PR3 | 사건은 커밋 뒤 응답(수동 PUBACK), 격리 파일, 재시도 시간 경고 | 없음 |
| 7 | (조건부) PR6 | 사건용 MQTT 연결 분리. 재측정 1 판단 기준을 넘을 때만 | 없음 |
| 8 | PR5 | 브로커 설정 변경안 | 없음(`mosquitto.conf`, compose 변경안) |
| 9 | 재측정 2 | 유실·중복 + backend 재시작 시 다시 오는지 | - |

- PR4를 PR2 앞에 둔다(D3 확정). 이유: PR2 뒤에는 DB `last_received_at`으로 상태 지연을 잴 수 없다(4.2). 같은 지표를 개선 전 코드에서도 먼저 찍고, 두 방식의 차이를 눈금 맞추기 측정으로 남긴다.
- PR 하나 = GitHub 이슈 하나. 이슈는 PR마다 따로 만든다(번호는 사용자가). PR 본문에 `Closes #<번호>`.

---

## 3. PR별 계획

모든 PR 공통.
- 실패하는 테스트를 먼저 쓴다(AGENTS §9). 꼭 넣는 네 가지: 정상 / 같은 메시지 두 번 / 비었거나 범위 밖 / 저장 실패.
- DB가 필요한 테스트는 Testcontainers PostgreSQL 17(기존 `*PostgresTest` 방식, ADR-0013).
- 끝내기 전에 `cd backend && .\gradlew.bat test`를 돌려 결과를 PR에 적는다.

### PR1. `agv_state.order_id` 길이 버그

**문제.** 계약은 "order의 `orderId`는 `task_id`와 같다"(`interface.md:223`). `fms_task.task_id`는 varchar(64)인데 `agv_state.order_id`는 varchar(40)이다 (코드 `V5__create_fms_task.sql:13`, `V2__create_tracking.sql:142`). FMS 미리 대기 order id는 `prefix + cellId + "-" + agvId + "-" + epoch밀리초 + "-" + 순번`이라 순번이 커지면 41자가 된다 (코드 `FmsMqttHandler.java:1469-1470`, `loadtest-missing-events.md` §11). 검사기는 길이를 보지 않는다(1.2). 그래서 AGV state 저장이 롤백된다(1.4).

**"넘친 칸이 order_id"를 시험으로 확인하는 방법.** PostgreSQL 오류 문구 `value too long for type character varying(40)`에는 칸 이름이 없다(확인 필요: 테스트에서 실제 문구를 찍어 본다). 그리고 varchar(40) 칸이 `agv_state`에 둘이다(`last_node_id :139`, `order_id :142`). 그래서 한 칸씩만 길게 만들어 가린다.

| 테스트 | orderId | lastNodeId | 기대 (지금 V2) |
| --- | --- | --- | --- |
| a | 40자 | 짧게 | 저장됨 |
| b | 41자 (FMS 형식 그대로, 순번 10000) | 짧게 | 실패, SQLState `22001` |
| c | 짧게 | 41자 | 실패, `22001` (같은 위험이 있다는 기록) |
| d | 2단계 b의 41자 문자열 길이 | - | `== 41` (FMS 형식으로 만든 문자열을 테스트가 직접 셈) |

a와 b가 orderId 하나만 다르므로 b의 실패 원인은 order_id다. 이 네 개는 마이그레이션 전 `main`에서 실패/통과가 위 표대로 나와야 한다(빨강 확인).

**확인됨 (#3): 넘친 칸은 `order_id`다.** 확인 방법: V11 전에 `JdbcTrackingRepositoryTest`의 a(40자)는 통과, b(FMS PARK-STAGE 모양 41자)는 `value too long for type character varying(40)`로 실패했다(테스트 실행, 문구에 칸 이름 없음). SQLState `22001`은 같은 조건(`postgres:17`, `varchar(40)` 칸에 같은 41자 값)에서 `psql` VERBOSITY verbose로 따로 확인했다. #3에서는 c·d를 만들지 않았다(사용자 결정).

**바꿀 것.**
- 변경안 `V11__widen_agv_state_order_id.sql`: `ALTER TABLE agv_state ALTER COLUMN order_id TYPE varchar(64);` (AGENTS §10: AI는 파일을 만들고 사람이 리뷰해 반영). 늘리는 변경이라 기존 행은 그대로다. **확인됨 (#3): 표를 다시 쓰지 않는다.** 확인 방법: 임시 `postgres:17`에서 행 1개를 넣고 `ALTER ... TYPE varchar(64)` 전후 `pg_relation_filenode`가 같았고(16384), 값도 그대로였다.
- `last_node_id`는 FMS·AGV 노드 id 최대 길이를 모름. 기준정보 노드 시트에서 최대 길이를 재고, 40을 넘을 수 있으면 같은 변경안에 넣는다(결정 D5).
- `MessageValidator`: AGV state의 `orderId`가 64자를 넘으면 `INVALID_VALUE`로 거부(결정 D6). 이유: PR2 뒤에는 한 행의 길이 오류가 일괄 저장 전체를 실패시킨다(PR2 저장 실패 참고). 거부는 카운터와 WARN 로그로 보인다.
- V11은 이 계획이 쓴다(D9 확정). T3-116 계획의 V11(배정 reason CHECK)은 쓰지 않는다(D0 확정: 이 계획이 T3-116·T3-117을 대신함). 그 CHECK 변경이 여전히 필요하면 V12 이후로 따로 낸다.

**테스트(먼저 실패).**
- 정상: 64자 orderId 저장·복구 왕복(`JdbcTrackingRepositoryTest`, Postgres).
- 두 번: 같은 AGV state 두 번 → 행 1개, 값 같음.
- 범위 밖: 65자 → 검사기 거부(`INVALID_VALUE`), 메모리·DB 안 바뀜. 빈 문자열·null orderId → 저장됨(VDA 5050에서 orderId는 빈 문자열일 수 있음, 확인 필요).
- 저장 실패: (지금 구조에서) 저장 예외 시 메모리가 바뀌는 현재 동작을 고정하는 테스트는 만들지 않는다. 이 동작은 PR2·PR3에서 바뀐다.

**끝난 기준.** 위 테스트 통과. 마이그레이션은 사람이 반영. 41자 FMS order id로 `agv_state` 저장 성공을 실제 앱 로그(`메시지 저장 실패` 0줄)로 확인.

**남는 위험.** 다른 문자열 칸도 길이 검사가 없다. 칸 길이 표와 검사기를 맞추는 일은 이 PR 범위 밖이다(이슈로 남김).

### PR4. 관측: 처리 결과 카운터, 상태 지연 히스토그램, 브로커 dropped, 로그 식별자

> 2026-12-07 사용자 결정으로 PR 3개(4-a → 4-b → 4-c), 이슈 3개로 나눈다(D17). 새 대화는 이 절과 맨 위 "이 저장소에서 일하는 규칙"만 읽고 PR4-a를 시작할 수 있게 썼다.
> 이 절의 줄 번호 기준: `main` = `a2a4f80`(PR1 머지 뒤). 각 PR 시작 때 줄 번호를 다시 확인한다.

**진행 상황**

| PR | 한 줄 | 이슈 | PR | 상태 |
| --- | --- | --- | --- | --- |
| 4-a | 처리 결과 카운터 + 요약 로그 + 로그 식별자 | #5 | #8 | 머지됨, PR #8 |
| 4-b | 상태 지연 히스토그램 | #6 | #9 | 머지됨, PR #9 |
| 4-c | 브로커 dropped 감시 | #7 | - | 구현·테스트 끝, PR 올림 (브랜치 `feat/7-broker-drop-watch`). D25 확정. 끝난 기준 측정(브로커 켜짐·꺼짐) |

**목적.** 다음 부하 측정에서 아래를 OnTrack 스스로 보여 주게 한다. 지금은 부하 도구와 로그를 사람이 맞춰 봐야만 안다.
1. 받은 수, 반영(커밋까지) 수, 저장 실패 수, 중복으로 버린 수 (카운터)
2. 상태 지연 분포 (히스토그램)
3. 브로커가 버린 메시지 수 (`$SYS` 감시)
4. 로그에서 메시지 하나를 끝까지 따라갈 식별자

근거: backend 로그에는 메시지마다 받음·저장을 적는 줄이 없어서 "로그에 없음"만으로 받았는지 가릴 수 없었다(측정, `loadtest-missing-events.md` §2.1). 저장 실패 ERROR에 msg_id가 없다(코드 `TrackingRunner.java:188`, 1.4).

**모든 4-x 공통 원칙**
- 동작을 바꾸지 않는다. 저장 순서, 응답 시점, 실패 처리 방식은 그대로다. "보이게 하는 것"만 한다.
- 새 의존성 없음(D4 확정). JDK `LongAdder`·`AtomicLong`·`ConcurrentHashMap`과 로그만 쓴다. Actuator·Micrometer는 `build.gradle:20-39`에 없다(코드).
- 싱글톤 빈의 공유 상태에 일반 `HashMap`을 쓰지 않는다(AGENTS §5).
- 메시지마다 INFO 로그를 찍지 않는다. 식별자는 지금도 WARN/ERROR가 나는 자리에만 더한다.
- **카운터와 히스토그램 구간은 비우지 않는다(누적, `sumThenReset` 쓰지 않음).** 요약 스레드가 지난번 스냅숏과의 차이로 주기 값을 계산한다(D19).
- 요약 로그: 별도 스케줄 스레드 1개가 10초(설정, D18)마다 INFO 한 줄. **누적 값은 반드시 넣는다.** 주기별 p50/p95/p99는 읽기 편하라고 덧붙인다(4-b).
  기존 `commLostTimer`(`TrackingRunner.java:55`)와 같이 쓰지 않는다. 그 작업은 `synchronized` 서비스 메서드를 불러서, `handle`이 잠금을 오래 잡으면 요약도 밀린다(가정).
- 외부 연결(브로커 감시)은 인터페이스 뒤에 두고 테스트에서 가짜로 바꾼다(AGENTS §5).
- 테스트 먼저(AGENTS §9). 꼭 넣는 것: 정상, 같은 메시지 두 번, 비었거나 범위 밖(예: 미래 ts로 지연이 음수).
- 요약 로그 형식(`key=value`)은 문서 `docs/measure/ingest-stats-log.md`(새 파일, 4-a)에 적는다. 측정 스크립트가 이 형식을 읽는다. 키는 더하기만 하고 지우거나 이름을 바꾸지 않는다.

**지금 코드에서 쓰는 자리 (코드, `a2a4f80`)**
- 흐름: `PahoMessageSubscriber.messageArrived`(`mqtt/PahoMessageSubscriber.java:79-86`) → `TrackingRunner.onMessage`(`config/TrackingRunner.java:184-190`) → `TrackingService.handle`(`service/TrackingService.java:138-162`, `@Transactional` 프록시, `config/TrackingConfig.java:61-68`).
- `handle`은 `HandleResult`(ACCEPTED/DUPLICATE/STALE/REJECTED, `service/HandleResult.java:13`)를 돌려준다. Runner는 지금 이 값을 버린다(`TrackingRunner.java:186`).
- `return HandleResult.accepted()`(`TrackingService.java:152`)는 **커밋 전**이다. 커밋은 프록시가 메서드 밖에서 한다(1.3). 그래서 "커밋까지 성공"은 Runner에서 `handle`이 정상 반환한 뒤에만 확실하다.
- 중복 판정 `:146-147`, 옛 값 `:149-150`, 거부 `:153-160`.
- 거부는 이미 이유별로 센다: `rejected` 맵(`:90`), 조회 `rejectedCount(reason)` `:516`, `rejectedCount()` `:526`. 새로 세지 않고 이것을 읽는다.
- 중복 키 `dedupKey`(`:549-560`): 사건·설비·라인은 `msg_id`, AGV는 `agv:{serialNumber}:{headerId}:{timestamp}`(`:556`). 계약: 모든 메시지에 `msg_id`(UUID, `interface.md:27`). VDA 5050 state만 `msg_id`가 없고 `serialNumber + headerId + timestamp`로 중복을 막는다(`interface.md:73`, `:258`).
- 지연의 두 시각: `ts = validate(...)`(`:142`), `receivedAt = clock.instant()`(`:143`). `:144`가 이미 `Duration.between(ts, receivedAt)`를 만든다. DB `last_received_at`이 이 `receivedAt`이다(`tools/loadtest/analyze.py:3-4`).
- 저장 실패 ERROR `TrackingRunner.java:188` `메시지 저장 실패 topic={}`. 거부 WARN `TrackingService.java:158` `메시지 거부 topic={} {}`.

#### PR4-a. 처리 결과 카운터 + 요약 로그 + 로그 식별자

**바꿀 파일(예상).**
- 새 `backend/src/main/java/com/sfaas3/team3/tracking/service/IngestStats.java`: 종류별·결과별 `LongAdder`, 실패 종류별 `LongAdder`, 스냅숏, 요약 줄 만들기.
- `config/TrackingRunner.java`: handle 전에 받음 +1, handle 정상 반환 뒤 `HandleResult`로 결과 +1, catch에서 실패 +1(예외 종류), 요약 스케줄 시작·종료, ERROR 줄에 `msg_key`.
- `service/TrackingService.java`: 거부 WARN에 `msg_key`. 실패 때만 쓰는 키 얻기 메서드(파싱 실패면 `unknown`).
- `config/TrackingConfig.java`, `src/main/resources/application.yml`: 요약 주기 설정(기본 10초).
- 새 `docs/measure/ingest-stats-log.md`: 요약 로그 형식.

**구분.**
- 종류: 토픽이 `/status`, `/data`, `/state`로 끝나면 STATE, 아니면 EVENT. `TrackingRunner.SNAPSHOT_TOPICS`(`:44-48`)와 같은 묶음이다.
- 결과: `ok`(반영, 커밋까지), `dup`, `stale`, `rej`, `fail`.
- 실패 종류(실패 때만 `instanceof`): `transient`(`TransientDataAccessException`), `nontransient`(`NonTransientDataAccessException`), 그 밖(`other`). 2026-12-07 사용자 결정: Spring 분류 그대로 세고 키 이름은 `fail_nontransient`(영구라는 뜻이 아님). 확인함(spring-tx·spring-jdbc 7.0.10 javap): DB 연결 실패 `CannotGetJdbcConnectionException` → nontransient, 커밋 실패 `TransactionSystemException` → other. 테스트로 고정.

**식별자.** 로그 키 이름은 `msg_key`, 값은 `dedupKey`와 같다. 파싱 전에 실패하면 `msg_key=unknown`. 요약 로그와 WARN/ERROR에 넣는 `key=value`의 키와 값은 영문만 쓴다. 저장 실패 ERROR는 예외가 프록시 밖으로 나와 Runner가 키를 모르므로, **실패 때만** payload를 다시 파싱해 키를 얻는다(메시지마다 하는 일은 늘지 않는다).

**요약 로그 형식 (초안. 4-a에서 확정해 `docs/measure/ingest-stats-log.md`에 적는다).**
```
ingest_stats period_s=10 recv_state=… ok_state=… dup_state=… stale_state=… rej_state=… fail_state=… recv_event=… ok_event=… dup_event=… stale_event=… rej_event=… fail_event=… fail_transient=… fail_nontransient=… fail_other=… rej_MALFORMED=… rej_UNKNOWN_TOPIC=… …
```
- 한 줄, 공백으로 나눈 `key=value`. 키와 값은 영문만 쓴다. 값에 공백 없음. 수는 모두 앱 시작 뒤 누적이다. 주기 값은 읽는 쪽이 앞 줄과의 차이로 구한다.
- 거부 이유 키는 `RejectReason` 값 전부를 0이어도 적는다.
- 검산식: 종류마다 `recv = ok + dup + stale + rej + fail`. `rej_state + rej_event = rej_<이유> 합`.
  - **조건: 처리 중인 메시지가 없을 때 정확히 맞는다.** 실행 중에는 처리 중인 수만큼 `recv`가 클 수 있다(지금은 콜백 스레드 1개, 1.1). 테스트는 처리가 끝난 뒤 비교한다.
  - 이 조건을 `docs/measure/ingest-stats-log.md`에도 그대로 적는다.

**메시지마다 하는 일.** `LongAdder.increment()` 2번, 토픽 `endsWith` 최대 3번. 잠금 없음. 새 객체 없음(가정: 경합 없는 `LongAdder`). 비용은 눈금 맞추기에서 ×10 처리량을 기준선과 비교해 확인하려 했으나, 따로 떼어 확인하지 못했다. ×10 처리량이 기준선보다 낮았지만(280.1 대 298.5건/s, 측정) 기준선과 조건이 여러 개 달라 원인을 가를 수 없다. 확인 필요(#17, `docs/measure/loadtest-calibration.md` 7절).

**테스트(먼저 실패).**
- `IngestStatsTest`(단위): 증가·스냅숏·차이, 요약 줄 형식(키 순서, 누적값), 0이어도 키가 나옴.
- Runner 단위 테스트(가짜 subscriber, `TrackingRunnerResyncTest` 방식).
  - 정상: 상태 1건 → `recv_state` 1, `ok_state` 1. 사건 1건 → `recv_event` 1, `ok_event` 1.
  - 두 번: 같은 msg_id 사건 두 번 → `ok_event` 1, `dup_event` 1.
  - 범위 밖: 빈 payload → `rej` +1, `rej_MALFORMED` +1, WARN에 `msg_key=unknown`. 5초 넘게 미래인 ts → `rej_FUTURE_TS` +1. 모르는 ID → `rej_UNKNOWN_ID` +1.
  - 저장 실패: 가짜 저장소 예외 → `fail` +1, ERROR 줄에 `msg_key`(로그 캡처).
  - 검산식이 맞음(처리가 끝난 뒤 비교).
- 백엔드 전체 테스트 통과.

**끝난 기준.** 위 테스트와 전체 테스트 통과. ×1 실제 앱에서 요약 줄이 10초마다 나오고 검산식이 맞는다(실행해서 확인).

**확인 결과 (측정, 2026-12-07).** 단위·전체 테스트: backend 1231개, 실패 0, 건너뜀 45(환경 변수 `T3_IT_DB_URL`·`T3_IT_MQTT_URL`가 있어야 도는 8개 클래스).
실제 앱: **fixture 재생으로 확인한 것이다. ×1 부하가 아니다.** ×1 부하에서의 확인은 눈금 맞추기 측정에서 한다.
- 조건: `docker compose up -d db mqtt`(프로젝트 `ontrack-agv-line-monitor`, 새로 만든 볼륨 `ontrack-agv-line-monitor_db-data`). Flyway는 빈 스키마에서 V1~V11을 새로 적용했다. 백엔드는 `bootRun`(기본 설정, 요약 주기 10초)으로 켰다. 재생은 `python tools/replay/replay.py tools/replay/scenarios/basic.jsonl`(재생기 출력 "메시지 2782개", 약 134초)로 했다.
- 주기: 요약 줄 18줄이 20:52:32.618부터 20:55:22.617까지 나왔다. 간격은 모두 10.000초(±0.002초)다.
- 마지막 줄(20:55:22, 재생이 끝나고 20초 뒤, 앞 줄과 값이 같아 처리가 끝난 상태): `recv_state=2686 ok_state=2685 rej_state=1 recv_event=96 ok_event=95 dup_event=1 rej_FUTURE_TS=1`, 나머지는 0.
  - state: 2686 = 2685 + 0 + 0 + 1 + 0. 맞음.
  - event: 96 = 95 + 1 + 0 + 0 + 0. 맞음.
  - 거부: `rej_state + rej_event` = 1 = `rej_FUTURE_TS` 1. 맞음. 실패: 0 = 0. 맞음.
  - `recv` 합 2782가 재생기가 보낸 수 2782와 같다.
- 거부 WARN 끝에 `msg_key=<msg_id>`가 붙었다(시나리오의 6초 미래 ts 1건). ERROR 줄은 0이다(저장 실패 없음). 저장 실패 ERROR의 `msg_key`는 단위 테스트로만 확인했다.
- 로그 파일: `backend/build/pr4a-run.log`(커밋하지 않음).

#### PR4-b. 상태 지연 히스토그램

**범위(D20).** 설비 status, 라인 status, AGV state 중 반영(ACCEPTED)된 것. 설비 data(DB에 안 씀)와 사건은 넣지 않는다. 거부·중복·옛 값은 들어가지 않는다.

**정의.** `receivedAt − ts`(`TrackingService.java:142-144`). DB 방식 `last_received_at − last_ts`와 같은 두 시각이다.

**기록 위치.** `handle` 안에서 반영 뒤(`:149-152` 근처). 커밋 전이다. **한계: 저장 실패한 메시지도 히스토그램에 들어간다.** 문서에 적는다.
> 정정(2026-12-07, #6 구현 때 확인): 위 한계 설명은 틀렸다. 저장 SQL은 `TrackingService.apply` 안에서 실행되므로, SQL이 실패하면 예외로 빠져 기록(`TrackingService.recordStateLatency`)에 닿지 않는다. **기록되는 실패는 커밋 단계 실패뿐이다**(커밋은 프록시가 `handle` 밖에서 함). `StateLatencyTrackingTest.saveSqlFailureIsNotRecorded`로 고정했다.
> 또 `lat_n`은 `ok_state`와 다르다. `ok_state`에는 설비 data가 들어가고(`IngestStats.kindOf`가 `/data`를 STATE로 셈) 히스토그램에는 들어가지 않는다(D20). 둘 다 `docs/measure/ingest-stats-log.md` 2.2에 적었다.

**구간.** 누적 `LongAdder` 배열(비우지 않음). 경계는 기준선 범위(×1 p99 0.070초 ~ ×20 p99 214.5초, 측정 `loadtest-baseline.md` §2)를 덮고, 통과 기준값 1초(p99 ≤ 1 s)와 5초(최대 < 5 s)(`loadtest-baseline.md` §3)를 경계에 넣는다. **경계 값 목록은 4-b에서 제안하고 사용자 승인을 받는다(D24, 아직 정하지 않음).**
> 확정(2026-12-07, D24): 위 경계(초) `0.01 0.015 0.02 0.03 0.05 0.07 0.1 0.15 0.2 0.3 0.5 0.7 1 1.5 2 3 5 7 10 15 20 30 50 70 100 150 200 300 500 700`, 넘침 칸 1개(`inf`). 한 칸은 `(아래, 위]`. 백분위는 nearest-rank(`analyze.py`의 `percentile`과 같은 순위)로 찾은 칸의 위 경계라 진짜 값은 그보다 작거나 같다. 칸별 최대 과대 비율은 33~67%(계산, 표는 `docs/measure/ingest-stats-log.md` 2.2). 기준은 "5초 미만"인데 칸은 "5초 이하"라, 정확히 5초인 표본은 통과로 잡힌다(문서에 적음). 경계 목록은 `LatencyHistogram`에 있고 `LatencyHistogramTest.boundsAreFixedByD24`가 고정한다.

**음수(D22).** ts가 0~5초 미래면 받아들이므로(`:145`, `:63`) 지연이 음수가 된다. 음수는 `lat_neg`로 따로 세고, 가장 낮은 구간에도 넣는다.

**요약 로그에 더할 것(초안).** 확정 형식은 `docs/measure/ingest-stats-log.md` 2.1·2.2다. 초안에 더해 `lat_max_s`(누적 정확한 최대), `lat_pmax_s`(주기 최대가 든 칸), `lat_le_s`(경계 목록, 매 줄)를 넣었다.
- 누적: `lat_n`, `lat_neg`, `lat_b=`(구간별 누적 수, 쉼표 목록).
- 주기(앞 스냅숏과의 차이로 계산): `lat_p50_s`, `lat_p95_s`, `lat_p99_s`. 그 백분위가 든 구간의 위 경계로 적는다(정확한 값 아님). 표본 0이면 `-`.
- 최대: 비우지 않는 원칙과 맞추는 방법은 4-b에서 제안한다(후보: 누적 최대만 정확히, 주기 최대는 "그 주기에 수가 늘어난 가장 높은 구간"). "최대 < 5 s" 판정은 5초 경계 위 구간의 주기 차이가 0인지로 할 수 있다(계산).

**한계(문서에 적는다).** 저장 실패한 메시지도 들어간다. 백분위는 구간 폭만큼 거칠다. DB 방식은 장비마다 2초 창의 마지막 값만 본다(`sampler.py:28-33`, `--window` 기본 2.0 `:60`). 그래서 표본 수가 다르다.

**바꿀 파일(예상).** 새 `service/LatencyHistogram.java`, `service/TrackingService.java`(기록), `service/IngestStats.java`(요약 칸), `docs/measure/ingest-stats-log.md`.
> 실제(#6): 위 넷 + `IngestStats` 생성자에 히스토그램을 넘기려고 `config/TrackingRunner.java`(5인자 생성자)·`config/TrackingConfig.java`(`trackingRunner` 빈)의 생성자 호출만 바꿨다.

**확인 결과 (측정, #6).** 실제 앱은 fixture 재생(`basic.jsonl`, ×1 아님)으로 요약 줄을 확인했다: `lat_n=2685`, `lat_b` 합 2685. 로그 `backend/build/pr4b-run.log`(커밋 안 함).

**테스트(먼저 실패).** 경계와 같은 값이 맞는 구간에 들어감, 음수(가장 낮은 구간 + `lat_neg`), 표본 0인 주기, 같은 상태 두 번이면 한 번만 기록(중복은 기록 전에 빠짐), 설비 data·사건·거부는 안 들어감, 누적 값이 주기를 넘어 줄지 않음.

#### PR4-c. 브로커 dropped 감시

**확인한 것 (측정, 2026-12-07).** 임시 `eclipse-mosquitto:2.0.22` 컨테이너에 저장소 `infra/mosquitto/mosquitto.conf`를 읽기 전용으로 붙여 `mosquitto_sub`로 봤다.
- `$SYS/broker/publish/messages/dropped`가 있다. 같은 묶음에 `.../received`, `.../sent`.
- 새로 구독하자마자 `retain=1`로 현재 값이 온다.
- 갱신 주기: 이미지 기본 설정 주석 `#sys_interval 10`, "Time in seconds between updates of the $SYS tree"(이미지 안 `/mosquitto/config/mosquitto.conf:190-192`). 저장소 설정에 `sys_interval`이 없으므로 기본 10초.
- 25초 관찰에서 `sent`는 약 11초 간격으로 두 번, `dropped`는 한 번만 왔다. 값이 바뀔 때만 다시 발행하는 것으로 보인다(가정, 관찰이 짧음).
- 지금 설정으로 구독이 된다: `allow_anonymous true`, ACL 없음.

**설계(D23).**
- 별도 MQTT 연결, 별도 client id. 처리용 연결(`ontrack-1`)과 같이 쓰지 않는다. 이유(가정): 그 연결이 밀릴 때 `$SYS` 알림도 같은 줄에 서서 늦거나 버려질 수 있다.
- 인터페이스(가칭 `BrokerStatsSource`) 뒤에 Paho 구현을 둔다. 테스트는 가짜 구현.
- 감시기(가칭 `BrokerDropWatcher`): 받은 값을 직전 값과 비교한다.
  - **구독 직후 받은 첫 값은 시작점으로만 쓴다**(WARN 없음, 증가분 0). retain 값이라 OnTrack이 켜지기 전의 누적이다.
  - 늘면: WARN 한 줄 + 증가분을 누적.
  - 같으면: 아무것도 안 한다.
  - **줄면: 브로커 재시작으로 보고 초기화**한다(그 값을 새 기준으로, 로그 한 줄).
  - 숫자가 아니면: 무시하고 WARN.
- **값은 브로커 전체 누적이다. 어느 클라이언트 몫인지 모른다**(`loadtest-missing-events.md` §10 ①). 이 점과 "줄면 초기화"를 코드 주석과 문서에 적는다.
- 요약 로그에 `broker_dropped`(마지막 값, 못 받았으면 `-`), `broker_dropped_inc`(OnTrack이 본 누적 증가분)를 더한다.

**바꿀 파일(예상).** 새 인터페이스·Paho 구현·감시기, `config/TrackingConfig.java`, `application.yml`(켜기/끄기, client id), `service/IngestStats.java`, `docs/measure/ingest-stats-log.md`.

**테스트(먼저 실패).** 첫 값이 5: WARN 없음, 증가분 0(시작점). 가짜 소스 0 → 5: WARN 1번, 증가분 5. 같은 값 두 번: WARN 없음. 숫자가 아님: 무시 + WARN. 감소 0 → 5 → 0 → 3: 초기화 뒤 3을 더해 증가분 8. 연결이 실패해도 메시지 처리에 영향 없음. 실제 브로커로 1개(Testcontainers Mosquitto. 기존 `MqttEndToEndTest` 방식을 쓸 수 있는지 확인 필요).

**확인 필요.** (아래 "확인 결과 (#7)"로 풀었다)
- 기존 `MessageSubscriber`·`PahoMessageSubscriber`(`cleanSession=false` 고정 `PahoMessageSubscriber.java:98`, QoS는 `MqttSettings`)를 두 번째 연결로 다시 쓸 수 있는지, `$SYS`에 `cleanSession=false`가 괜찮은지.
- `dropped`가 바뀔 때만 발행되는지(더 긴 관찰).

**확인 결과 (#7, 2026-12-08).**
- 다시 쓴다(코드). client id·QoS는 `MqttSettings`를 하나 더 만들면 된다(`new MqttSettings(url, "ontrack-sys-1", 0)`). cleanSession만 고정이라 `PahoMessageSubscriber(MqttSettings, boolean cleanSession)` 생성자를 더했다. 기존 생성자는 `false` 그대로다. 로그 끝에 `client_id=`만 덧붙였다. `BrokerStatsSource` 인터페이스는 만들지 않고 `MessageSubscriber`를 쓴다(사용자 결정).
- 바뀔 때만 발행된다(측정, 95초). 갱신 주기는 약 11초였다. 방법과 값은 `docs/measure/ingest-stats-log.md` 2.3.
- 테스트: `BrokerDropWatcherTest`(11), `IngestStatsTest`(+1, 기존 2개는 줄 끝 키 때문에 기대값을 늘림), `TrackingRunnerIngestStatsTest`(+1), `BrokerDropWatcherMosquittoTest`(실제 Mosquitto 2.0.22, 테스트 리소스 `mosquitto/broker-watch.conf`: 대기열 5, `sys_interval 1`, 고정 sleep 없이 최대 60초 기다림). backend 전체 1266개, 실패 0, 건너뜀 45.
- 실제 앱(측정, 2026-12-08): `docker compose up -d db mqtt` + `bootRun`(기본 설정). 두 연결이 `client_id=ontrack-sys-1`, `client_id=ontrack-1`로 따로 붙었다. 시작점 `broker_dropped=0`(INFO), 요약 줄 6줄 모두 끝이 `broker_dropped=0 broker_dropped_inc=0`. 버림이 생기는 상황은 실제 앱에서 만들지 않았다(단위·Mosquitto 테스트로만 확인). 로그 `backend/build/pr4c-run.log`(커밋 안 함).

**끝난 기준 (측정, #7, 2026-12-08).** 같은 PC, 기본 설정 `bootRun`, 로그는 `backend/build/`(커밋 안 함).
- 브로커가 켜진 경우(`docker compose up -d db mqtt`): `Started Team3Application in 2.515 seconds`. 요약 줄 끝 `broker_dropped=0 broker_dropped_inc=0`(`pr4c-run.log`).
- 브로커가 꺼진 채 시작(`docker compose up -d db`만): `Started Team3Application in 2.495 seconds`. 켜진 경우와 차이 없음(1회씩 잰 값). 요약 줄은 10초 간격으로 나왔고 끝은 `broker_dropped=- broker_dropped_inc=0`(`pr4c-nobroker-run.log`).
  - 감시 연결 실패 WARN `MQTT 연결 실패 … client_id=ontrack-sys-1`은 한 번이 아니라 **5초 재시도마다 쌓인다**. 처리용 연결(`client_id=ontrack-1`)과 같은 방식이다(브로커가 꺼져 있던 11:07:10~11:08:05, 약 55초 동안 연결마다 12줄). `브로커 감시 시작 실패` WARN은 0줄(연결 실패는 예외가 아니라 뒤에서 재시도).
- 그 상태에서 `docker compose up -d mqtt`(11:08:05.8): 감시 연결이 다음 재시도에 스스로 붙었다(11:08:10.7, `reconnect=false`, 첫 연결이므로). 시작점 `broker_dropped=0`, 다음 요약 줄(11:08:20.5)부터 `broker_dropped=0 broker_dropped_inc=0`. 처리용 연결도 11:08:10.9에 붙었다.

#### PR4 전체에 남는 위험

- 요약 로그와 카운터의 비용은 "작다"로 추정만 했다(가정). 눈금 맞추기에서는 관측 비용을 따로 떼어 확인하지 못했다. ×10 처리량이 기준선보다 낮았지만(280.1 대 298.5건/s, 측정) 조건이 여러 개 달라 원인을 가를 수 없다. 확인 필요(#17: 같은 조건에서 관측을 켜고 끈 두 실행 비교).
- 요약 로그 형식이 측정 스크립트와의 약속이 된다. 키를 바꾸면 스크립트가 깨진다.
- `$SYS` 감시는 브로커 설정(`sys_interval`, 익명 접속, ACL)에 기댄다.

### 눈금 맞추기 측정 (PR4 뒤, PR2 전)

> 2026-12-08 사용자 결정으로 도구 PR 2개 + 결과 PR 1개로 나눈다(D27). 측정은 도구 PR A·B가 머지된 뒤, 사용자가 자리에 있을 때 한다.

**진행 상황**

| PR | 한 줄 | 이슈 | PR | 상태 |
| --- | --- | --- | --- | --- |
| A | 요약 로그를 단계별로 읽는 도구 `tools/loadtest/ingest_log.py` | #11 | #12 | 머지됨, PR #12 |
| B | `analyze.py` 전체 장비 모집단·같은 경계 칸별 수, 비교표 스크립트, 판정 기준·측정 절차 | #13 | #15 | 머지됨, PR #15 |
| 측정 | 본 측정 2차(`calib_main2`, 커밋 `4db00c7`) | - | - | 끝남(2026-12-09). 1차(`calib_main`)는 절전으로 버림 |
| C | 측정 결과 `docs/measure/loadtest-calibration.md` | #16 | - | 작성 중 (브랜치 `docs/16-calibration-result`) |

**목적.** PR2 뒤에는 상태 지연을 앱 히스토그램으로만 잰다. 기준선은 DB 방식으로 쟀다. 두 방식이 같은 상태에서 얼마나 다른지 먼저 재 두어야 개선 전후를 비교할 수 있다.

**조건.** PR4만 들어간 코드(저장 방식은 기준선과 같음). 브로커·DB·PC·발생기 설정은 4.1과 같다.
- **빈 DB에서 시작한다**(새 볼륨). #6 실제 앱 확인은 4-a의 DB 볼륨을 다시 써서 차량 사건 95건이 복구된 상태로 시작했다.
  > 실제(2026-12-09, #16): 새 볼륨이 아니라 기존 db 컨테이너 볼륨 안에 새 DB `calib_main2`를 만들었다(빈 DB, Flyway V1~V11 적용). 결과 문서 3절.

**단계.** ×1과 ×10만, 짧게. 길이는 각 단계 300초(가정: 기준선 ×10에서 지연이 처음 3분 안에 커지기 시작했는지 확인 필요. 아니면 600초). 사이 멈춤과 밀림 확인은 4.3.
> 확정(2026-12-08, D16): **×1 300초, ×10 600초.** 이유: 기준선 ×10은 180초 시점 p99 0.070초, 420초 시점 10.7초였고, 재실행은 240초 0.079초, 270초 1.736초였다(측정, `loadtest-baseline.md` §6, `run/stages.json`). 300초면 지연이 커지는 구간을 거의 재지 못한다. 또 처리량이 처리 한계가 아니라 입력 값으로 나와 관측 코드 비용(×10 처리량을 기준선과 비교)을 볼 수 없다.

**측정 전 확인(2026-12-08 사용자 지시).** `git diff 14301a2 <측정에 쓸 커밋> -- backend fms simulators infra compose.yml`가 0줄인지 확인하고, 실제로 쓴 커밋을 결과 문서에 적는다.

**41자 주문 ID 확인(D26, PR1 끝난 기준의 남은 부분).** FMS `parkSeq`는 메모리 `int`이고 FMS가 켜질 때 0부터 센다(코드 `FmsMqttHandler.java:141`, `:1470`). 41자는 10,000번을 넘어야 나오므로 짧은 측정에서는 안 나올 수 있다(가정). 측정 중 41자가 나왔는지는 DB `max(length(order_id))`, FMS 로그, backend `메시지 저장 실패` 줄 수, 단계별 `fail_*`로 본다. **저절로 나오지 않으면, 모든 단계와 기록(셈, DB 조회, 로그 복사)이 끝난 뒤 맨 마지막에 한 건을 넣어 확인한다.** 측정 구간에 섞지 않는다. FMS가 그 메시지에 반응했는지도 로그로 본다.

**단계 실행 스크립트(D27).** 기준선처럼 저장소 밖에 둔다. 실제로 쓴 스크립트를 결과 폴더에 저장하고 결과 문서에 위치를 적는다.

**두 방식을 같은 장비·같은 구간으로 맞춘다.**
- DB 방식: `sampler.py` + `analyze.py`(기준선 명령 그대로), `last_received_at − last_ts`.
- 앱 방식: PR4 요약 로그 히스토그램, 처리 시작 시각 − ts.
- 대상(D21, 2026-12-07 바꿈): 앱 히스토그램은 진짜/복제를 나누지 않는다(제품 코드에 시험 도구 규칙을 넣지 않음). 앱은 처리한 상태 메시지 전부를 센다. 그래서 DB 방식을 **두 모집단으로** 계산해 비교한다.
  - 앱과 같은 모집단: 전체 장비(복제 거르기 없음). 지금 `analyze.py`는 복제가 있는데 `--devices`가 없으면 멈춘다(`analyze.py:156-159`, `ap.error`). 그래서 거르지 않는 선택지를 더해야 한다(눈금 맞추기 전에 할 일, 확인 필요).
    > 해결(#13): `analyze.py --all-devices`. `--devices`를 주면 거르지 않은 값 `latency_unfiltered`도 같이 낸다.
  - 기준선과 같은 모집단: 진짜 + 그 단계 `devices.csv`(`latency_all`, 기준선 명령 그대로).
- 기준선 숫자의 모집단(확인함). 기준선 표의 상태 지연은 `analyze.py`의 `latency_all`(진짜 + 그 단계 활성 복제, 멈춘 복제 제외)이다. 확인 방법: 원시 결과 `C:\study\ontrack-evidence\2026-12-03-loadtest\run\x1\analyze.json`, `x10\analyze.json`의 값을 표와 대조했다(측정).
  - ×1: `latency_all` p99 0.06984초(표 0.070), n 20,246, `active_replicas` 0. 진짜 장비만이고 `latency_real`과 같다.
  - ×10: `latency_all` p99 57.729초(표 57.73), n 180,139, `active_replicas` 306. 참고로 `latency_real` p99 57.710초(n 18,445), `latency_replica` p99 57.742초(n 161,694).
- 구간: 요약 로그 주기 경계에 맞춰 DB 쪽 구간도 자른다.
- **할 일(#6에서 정함): DB 쪽 지연 값도 앱 히스토그램과 같은 경계(D24, 요약 줄 `lat_le_s`)로 나눠 칸별 수를 비교한다.** 앱 백분위는 칸의 위 경계라 칸 폭만큼 거칠다. 같은 경계로 나누면 두 방식의 차이에서 칸 폭 오차가 사라진다. 정확한 값끼리의 비교(DB p50/p95/p99/최대)는 그대로 따로 적는다. `analyze.py`에 같은 경계로 세는 선택지를 더해야 한다(확인 필요).
  > 해결(#13): `analyze.py --ingest <ingest_log 결과>`(D28). 비교표는 `compare_latency.py`. 값이 0인 로그의 재시작 감지(PID로 실행 나누기)는 #14로 따로 한다.

**판정 기준 (2026-12-08 사용자 승인, #13). 이 기준은 측정 전에 정했고 측정 뒤에는 바꾸지 않는다.**

원문(받은 그대로):

> 판정 기준 (단계마다)
> 1. 포함 관계(필수): 모든 칸에서 DB 수 ≤ 앱 수 (구간 경계 오차 ±1 허용).
>    깨지면 전제가 틀린 것이므로 원인부터 찾는다.
> 2. 판정 일치(필수): "p99 ≤ 1초", "최대 < 5초(5초 위 칸이 0)" 가 두 방식에서 같다.
> 3. 백분위 칸: DB 를 칸으로 센 p50/p95/p99 가 앱과 같은 칸이면 같다고 본다.
>    한 칸 차이는 "경계 근처" 로 원인을 적고, 두 칸 이상이면 "다르다" 로 보고 PR 2 전에 원인을 본다.
> 4. 기록만 할 것(문턱 없음): 표본 비율 DB n / 앱 lat_n, 칸 경계마다 누적 비율 차이의 최대값,
>    DB 정확한 pXX 와 앱 칸 위 경계의 차이(초).

비교표(`tools/loadtest/compare_latency.py`)가 내는 방법(사용자 지시, 2026-12-08).
- 기준 1, 2는 통과/실패. 기준 3은 같음/한 칸 차이/다름(p50·p95·p99 각각). 기준 4는 값만.
- 앱이나 DB 표본이 0이면 "판정 불가".
- 판정은 "전체 장비" 모집단(앱과 같은 모집단, D21)으로 한다. "진짜 장비 + devices.csv" 값은 참고로 같이 낸다.
- 구현에서 정한 것: 기준 2의 DB 쪽 p99도 칸으로 센 값으로 본다(1초가 경계라 정확한 값으로 봐도 결과가 같다(계산)). 5초 칸은 "5초 이하"라 정확히 5초인 표본은 통과로 잡힌다(4-b와 같음). 기준 4의 누적 비율 차이는 `DB 누적/DB n − 앱 누적/앱 n`이고, 절댓값이 가장 큰 경계의 부호 있는 값을 낸다.

**측정 절차 (#13, 2026-12-08 사용자 승인. 측정 날 사용자가 따른다)**

준비 (시작 전)
1. 쓸 커밋을 정하고 `git diff 14301a2 <커밋> -- backend fms simulators infra compose.yml`가 0줄인지 본다. 커밋을 결과 문서에 적는다.
2. 빈 DB로 시작한다. 기준선처럼 부하 전용 DB·브로커(`lt-db`, `lt-mqtt` 1884)를 쓴다(4.1). 기존 컨테이너와 볼륨은 켜거나 지우지 않는다.
   - 추천안(2026-12-08 사용자): 볼륨을 건드리지 않고, 단계마다 새 DB 이름을 만든다(예: `<날짜>_x1`, `<날짜>_x10`). Flyway가 빈 DB에 V1~V11을 새로 적용한다. backend DB 접속 설정과 `sampler.py --db`를 단계마다 그 이름으로 바꾼다. 그래서 backend는 단계마다 새로 켜고 로그 파일도 단계마다 나뉜다(3번). 확인 필요: 측정 직전에 확정한다(DB를 만드는 명령, 접속 설정을 바꾸는 방법, 쓴 DB 이름을 결과 문서에 적는다).
   > 확정(2026-12-08 사용자 결정, 12-09 실행, #16): 부하 전용 컨테이너(`lt-*`) 대신 개인 저장소 db 컨테이너(5433)·mqtt 컨테이너(1883)와 `calib-redis`(127.0.0.1:6380)를 썼다. 단계마다가 아니라 ×1·×10이 **한 DB `calib_main2`**를 쓰고 backend는 한 번 켰다(로그 파일 하나, 구간은 `stages.json`). DB는 `psql -d postgres -c "CREATE DATABASE <이름>"`(같은 이름이 없는지 먼저 조회)로 만들고, 접속은 backend 프로세스 환경 변수 `DB_URL`로 바꿨다. 결과 문서 3절·11절.
3. backend 표준 출력을 파일로 남긴다(`ingest_log.py` 입력). 요약 주기는 기본 10초(D18). backend를 다시 켜면 새 파일에 남긴다(실행 하나 = 로그 파일 하나). 같은 파일에 들어가도 고른 구간이 한 실행 안이면 계산된다(#13).
4. 진짜 공장 ×1(backend, FMS, AGV 시뮬레이터, 생산 시뮬레이터)을 4.1처럼 켠다. 계획 발행은 사용자가 화면에서 직접 한다.
5. 측정기를 켠다(세 도구 모두 단계 내내 한 번): `sampler.py`(`--window` 기본 2초), `recorder.py`, `measure_proc.ps1`, `jstat`, `loadtest_count.py watch`. 기준선 `loadtest-baseline.md` §5와 같은 명령.
6. 단계 실행 스크립트는 저장소 밖에 두고, 실제로 쓴 것을 결과 폴더에 저장한다(D27).

순서
1. ×1 300초(복제 없음, D16).
2. 밀림이 풀렸는지 확인한다(4.3). 풀릴 때까지 기다린 시간을 적는다.
3. ×10 600초: `loadgen.py --scale 10 --duration 600 --workers 4 --port 1884 --out <결과>/x10`.
   > 실제(#16): 브로커가 1883이라 `--port 1883`. 나머지 같음. 단계 실행은 저장소 밖 스크립트(D27).
4. 밀림 확인(4.3).
5. 기록: backend 로그 복사, `loadtest_count.py count`, DB `max(length(order_id))`, FMS 로그.
6. 41자 주문 ID가 저절로 나오지 않았으면, 모든 단계와 기록이 끝난 뒤 맨 마지막에 한 건을 넣어 확인한다(D26). 측정 구간에 섞지 않는다.
7. 분석(단계마다). 단계 구간은 단계 실행 스크립트가 남긴 시작·끝 시각으로 한다.
   ```bash
   python tools/loadtest/ingest_log.py <backend 로그> --from <단계 시작> --to <단계 끝> > <결과>/x10/ingest.json
   python tools/loadtest/analyze.py <결과>/run --ingest <결과>/x10/ingest.json --sampler-commits 3 \
       --devices <결과>/x10/devices.csv > <결과>/x10/analyze-calib.json
   python tools/loadtest/compare_latency.py --stage x1 <x1 ingest> <x1 analyze-calib> \
       --stage x10 <x10 ingest> <x10 analyze-calib> > <결과>/compare.md
   ```
   - `--sampler-commits 3`은 기준선 분석 명령과 같다(`loadtest-baseline.md` §5).
   - ×1에 devices.csv가 없으면 `--all-devices`를 쓴다(복제가 없으면 두 모집단이 같다).
   - 기준선 표와 같은 방식의 값(구간 `[from, to)`)이 필요하면 기준선 명령을 그대로도 돌린다.
     > 실제(#16): 이번에는 돌리지 않았다. 결과 문서 7절에서 구간 규칙이 다르다고 적었다.

같이 확인할 것 (단계마다)
- `ingest_log.py` 결과: 검산식 `checks`에 "불일치"가 없는지, `gaps`, `broken_lines`, `duplicate_lines`, `fail_*`(41자 저장 실패), `broker.dropped_inc`.
- 비교표 기준 1이 실패면 결과를 해석하기 전에 원인부터 찾는다(판정 기준 원문).
- 발생기 `summary.json`의 `validity.valid`, sampler의 "1초 넘은 샘플" 수.
- backend `메시지 저장 실패` 줄 수.
- ×10 처리량(`per_s.ok_state`)을 기준선 ×10과 비교한다(관측 코드 비용, D16의 이유).
  > 결과(#16): 280.09건/s로 기준선 298.5건/s보다 낮았다(측정). 기준선과 다른 조건이 여럿이라 관측 코드 비용으로 볼 수 없다. 원인은 확인 필요(결과 문서 7절, 관측 비용 따로 재기 #17).

PC에서 미리 할 일 (측정 전)
- `python -m unittest discover -s tools/loadtest -v` 통과 확인.
- 도구 리허설: 짧은 ×1(예: 60초)로 로그 파일 → `ingest_log.py` → `analyze.py --ingest` → `compare_latency.py`가 끝까지 도는지 본다. 결과는 측정에 쓰지 않는다.
- JDK 21, Python 3.11, `paho-mqtt==2.2.0`, 이미지 태그(`postgres:17`, `eclipse-mosquitto:2.0.22`) 확인.
- 결과 폴더를 저장소 밖에 만든다(예: `C:\study\ontrack-evidence\<날짜>-calibration\`). 기준선 폴더는 읽기만 한다.
- 같은 PC에서 잰다(4.1). 다르면 적는다.

**문서에 남길 것.** 단계별로 두 방식의 p50/p95/p99/최대와 그 차이, 표본 수(DB 방식은 2초 창 때문에 표본이 적다, 4.2). 차이가 왜 생기는지 아는 것만 적는다(예: 히스토그램 구간 폭, sampler 창). 모르는 것은 "모름".

**쓰는 곳.** 재측정 1·2에서 기준선 값과 비교할 때 이 차이를 오차 폭으로 같이 적는다. 재측정 1의 "사건 연결 분리" 판단에도 쓴다.

**결과물.** `docs/measure/loadtest-calibration.md`(#16).

### PR2. 상태: 메모리 원본 + 바뀐 것만 주기 일괄 저장

> 2026-12-09 사용자 승인(D30~D39). 이 절의 줄 번호 기준: `main` = `ee40f32`. 각 PR 시작 때 줄 번호를 다시 확인한다.
> 처음 판(2026-12-04)의 "UPSERT WHERE 조건", "레코드 맵 swap + merge"는 D31·D32로 바꿨다. ADR 초안은 부록 A. D-041(건별 저장)을 상태 표에 대해 대체한다.

**진행 상황**

| PR | 한 줄 | 이슈 | PR | 상태 |
| --- | --- | --- | --- | --- |
| 2-a | 상태 표 4개를 `batchUpdate`로 쓰는 저장소 메서드 + 이 계획 갱신 | #19 | #21 | 머지됨 (2026-12-09) |
| 2-b | 바뀜 표시와 꺼내기(메모리), 상태 입구 `handleState`·`markCommLost` | #22 | #23 | 머지됨 (2026-12-09) |
| 2-c-1 | 주기 묶음 저장기, 묶음 전체 실패 처리, WARN·INFO, 통계, 종료 저장 | #24 | #26 | 머지됨 (2026-12-10) |
| 2-c-2 A | 한 행 실패 savepoint, 따로 쓰는 키(떼어 내기·돌려보내기), ERROR 간격 | #25 | #28 | 머지됨 (2026-12-10) |
| 2-c-2 B | 안전장치(일시·연결 오류가 아닌 실패 연속 N번이면 행마다 가려내기) | #27 | - | 구현함, PR 전. 브랜치 `feat/27-flusher-rollback-fail`. DB를 끄는 측정(2026-12-11)으로 판정을 고쳤다(아래 "2-c-2 B 결과") |
| 2-d | 저장 방식 설정, 시작·종료 순서, 요약 로그 키, 형식 문서 | #29 | - | 리뷰 전 (브랜치 `feat/29-state-write-mode`) |
| 문서 | ADR-0024(부록 A) | - | - | 재측정 1 뒤 문서 PR로(2-d에서 뗌) |

**바뀌는 길 (`batch` 모드).** `immediate` 모드(기본값, D36)는 지금과 같다.
```
상태 메시지 → Runner → service.handleState (synchronized, 트랜잭션 없음)
              파싱 → 검사 → 중복 → 메모리 반영 → 바뀜 표시 → 알림 → 지연 기록
1초 판정    → service.markCommLost (synchronized, 트랜잭션 없음) → 메모리 → 바뀜 표시 → 알림
저장 스레드  → 1초마다(고정 지연) service.drainStateChanges() (synchronized, 메모리만)
              → 잠금 밖에서 한 트랜잭션: equipment_event, equipment_state, line_state, agv_state batchUpdate → 커밋 1번
사건 메시지 → service.handle (@Transactional) : 지금과 같음 (PR3 범위)
```
- 상태 메시지 처리에서 DB가 빠진다. DB가 느리거나 멈춰도 상태 처리·화면·끊김 판정은 계속된다(가정, 2-b 테스트와 재측정 1로 확인).
- 경보는 영향 없음. `AlertTrackingListener`가 판정을 다른 스레드로 넘기고 그 스레드가 자기 트랜잭션을 연다(코드 `AlertTrackingListener.java:28-34`). `handle`의 트랜잭션 안의 SQL은 tracking 저장 SQL뿐이다.

**"행을 쓰는 길이 하나" 확인 (코드, `ee40f32`, 2026-12-09).** 상태 표 4개(`equipment_state`, `line_state`, `agv_state`, `equipment_event`)를 쓰는 곳 전부.

| 곳 | 쓰는 표 | 언제 | `batch` 모드에서 |
| --- | --- | --- | --- |
| `JdbcTrackingRepository.saveEquipment`(`:119-146`) | `equipment_state`, `equipment_event` | 아래 두 호출 | 저장 스레드만 부른다(2-c) |
| `JdbcTrackingRepository.saveLine`(`:149-160`), `saveAgv`(`:163-180`) | `line_state`, `agv_state` | 아래 두 호출 | 같음 |
| `TrackingService.apply` 상태 분기(`:263`, `:280`, `:291`) | 세 표 + 이력 | 설비 status, 라인 status, AGV state | `handleState`로 가서 SQL 대신 바뀜 표시(2-b) |
| `TrackingService.checkCommLost`(`:196`, `:200`, `:204`) | 세 표 + 이력 | 1초 판정 | `markCommLost`로 가서 바뀜 표시(2-b) |
| `TrackingService.apply` 사건 분기(`:266-274`, `:283-287`, `:294-317`) | 없음(`equip_event_message`, `work_order*`, `fms_task*`) | 사건 | 그대로. 상태 표를 쓰지 않는다 |
| `restore`, `loadAll`(`:185-227`) | 없음(읽기만) | 시작 | 그대로 |
| 마이그레이션 트리거·외래 키 | 없음 (`V2__create_tracking.sql:80-151`에 트리거·FK 없음, 다른 표의 FK도 이 표를 가리키지 않음) | - | - |
| `tools/local/Reset-Plan.ps1:4-5` | 네 표 TRUNCATE | 사람이 로컬 초기화할 때. README 1단계가 스택(backend 포함)을 먼저 끈다(`tools/local/README.md` "직접 실행") | 겹치지 않는다. 정상 종료 때 마지막 저장이 끝난 뒤 지운다 |
| 테스트 `TrackingDb.clear` | TRUNCATE | 테스트만 | 해당 없음 |
| `tools/loadtest/sampler.py:29-33`, `docs/measure/loadtest_count.py` | 없음(읽기만) | 측정 | DB가 최대 1주기 늦게 보인다(4.2) |

결론: 앱 안에서 값을 쓰는 곳은 `TrackingService`의 상태 분기와 `checkCommLost` 두 곳뿐이고, 둘 다 `batch` 모드에서 바뀜 표시로 바뀐다. 그래서 `batch` 모드에서 행을 쓰는 길은 저장 스레드 하나다. 따로 정할 것 없음.

**"바뀜"의 정의(D1 그대로).** 메시지를 반영하거나 끊김으로 바꾸면 그 키는 바뀜이다. `last_received_at`이 매번 바뀌므로 보내는 장비는 사실상 매 주기 저장된다. 기존 측정 도구와 DB 의미("최근 수신")가 그대로다.

**바뀜 표시와 꺼내기 (D31).**
- 표시에는 **키와 처음 표시 시각만** 담는다. 표마다 `ConcurrentHashMap<String, Instant>`(`putIfAbsent`). 값은 꺼낼 때 메모리(`CurrentStateStore`)에서 읽는다. 메모리에는 늘 최신 값만 있으므로 옛 값을 들고 있는 곳이 없다.
- 설비 상태 변화 이력은 합치지 않고 `ConcurrentLinkedDeque`에 쌓는다(D30). 길이는 `AtomicInteger`로 센다(`size()`는 전체를 센다).
  - Queue가 아니라 Deque인 이유(2-b에서 바꿈, 사용자 승인): 저장에 실패한 이력을 큐 **앞**으로 원래 순서대로 되돌려야 한다(D35). 그래야 상한을 넘을 때 가장 오래된 것부터 버린다.
  - 이력의 넣기·버리기·꺼내기·되돌리기는 작은 잠금 하나(`eventLock`) 안에서 한다. 두 곳이 동시에 상한을 맞추다 하나를 더 버리는 일을 막는다. 이력은 초당 몇 건이라(D7 계산) 잠금 비용은 작다. 바뀜 표시(`ConcurrentHashMap`)는 이 잠금을 쓰지 않는다.
- 쓰는 쪽(`handleState`·`markCommLost`, 서비스 잠금 안): 메모리 반영 → 바뀜 표시 → 이력 큐.
- 꺼내는 쪽(`drainStateChanges`, 같은 잠금 안): **이력 큐 꺼내기 → 키마다 표시 지우기(`remove`) → 메모리 읽기.** 지운 뒤 새 값이 오면 다시 표시되어 다음 주기에 쓴다(두 번 써도 결과는 같다). 이력을 먼저 꺼내므로, 꺼낸 이력의 상태(또는 더 새 상태)는 같은 커밋에 들어간다. 잠금 안이라 지금은 순서가 섞이지 않지만, 잠금을 빼도(예: Redis 저장소) 놓치지 않게 이 순서를 지킨다.
- 꺼내기는 메모리만 읽어 짧다. DB 쓰기는 잠금 밖이라 `handle`이 DB를 기다리지 않는다.

**UPSERT 조건 (D32).** 넣지 않는다. SQL은 지금 한 건 저장과 같다.
- 이유 1: `batch` 모드에서 행을 쓰는 길이 하나다(위 확인 표).
- 이유 2: 끊김으로 바뀐 레코드는 `last_received_at`이 그대로다(코드 `EquipmentState.java:44-47`, `LineState.java:20-22`, `AgvStatus.java:52-55`). 시각 비교로는 "더 새 것"을 가를 수 없다.
- 이유 3: 서버 시계가 뒤로 가면 시각 조건이 정상 값을 막는다.
- 한계: OnTrack을 여러 대 띄우면 서로 덮어쓴다. 지금은 한 대만 띄운다는 전제다(여러 대는 B 단계, D-049). ADR에 적는다.

**상태 변화 이력 (D30).** `equipment_event`는 설비 status(QoS 0)에서 OnTrack이 만든 기록이다(설비 event 토픽 QoS 1은 `equip_event_message`, 이번 범위 아님). 같은 묶음, 같은 트랜잭션에 넣는다. 프로세스가 죽을 때(kill, 전원) 최대 1주기의 이력 손실을 허용한다(사용자 결정). 정상 종료, DB 일시 장애, 한 행 실패에서는 잃지 않는다.

**트랜잭션 경계 (D33).** 상태 메시지는 트랜잭션이 없는 새 입구 `handleState`, 끊김 판정은 `markCommLost`로 간다. Runner가 모드를 보고 고른다. 사건 입구 `handle`(`@Transactional`)과 `checkCommLost`(`@Transactional`)는 바꾸지 않는다(`immediate` 모드는 이 둘을 그대로 쓴다).
- 2-b에서 한 것(사용자 승인): `handle`의 동작은 그대로다(`@Transactional`, `synchronized`, 처리 순서 같음). 본문만 private `process()`로 옮겨 `handleState`와 같이 쓴다. 트랜잭션은 부른 입구가 정한다(`handle`만 `@Transactional`). `checkCommLost`는 한 줄도 바꾸지 않았다. 같은 메시지를 두 입구에 넣으면 요약 값(recv·ok·dup·rej, 거부 이유, 지연)이 같다(테스트로 고정).
- 이유: `@Transactional`은 메서드를 시작할 때 커넥션을 잡는다(2-d에서 확인: 풀이 DB가 꺼진 것을 안 뒤에는 본문 전에 실패한다. 2-b는 batch 입구가 저장소를 부르지 않는 것까지만 확인했다). SQL만 빼고 트랜잭션을 두면 상태 메시지마다 커넥션을 빌리고, DB가 멈추면 상태 처리가 시작부터 실패한다.

**묶음 저장 트랜잭션 (D34).** `StateFlusher`는 `TransactionTemplate`(프로그램 방식)을 쓴다. 한 행 다시 쓰기는 savepoint(`PROPAGATION_NESTED`)다.
- AGENTS §5 "@Transactional은 Service에"의 예외다. 이유: "묶음 시도 → 실패하면 행별 다시"를 한 클래스 안에서 해야 하는데, 같은 클래스 안 호출은 `@Transactional` 프록시를 거치지 않는다(self-invocation).

**저장 주기(D2).** 설정 `ontrack.tracking.state-flush-interval`, 기본 1초. `scheduleWithFixedDelay`(앞 저장이 끝난 뒤부터 센다. 저장이 주기보다 길어도 겹쳐 쌓이지 않는다).

**저장 실패 (D35).** 실패 종류는 `IngestStats.classify`를 그대로 쓴다.
- 묶음 전체 실패(일시 오류, 연결 실패, 그 밖): 표시를 되돌린다. 키는 처음 표시 시각을 그대로 두고 다시 넣고, 이력은 큐 앞으로 되돌린다. 다음 주기에 다시 한다. 횟수 제한은 없다(상태는 장비 수만큼만 쌓인다). `flush_fail` +1, 종류별 +1, 연속 실패 수.
  - WARN: 연속 실패의 첫 번째와 그 뒤 30번마다(설정 `state-flush-warn-every`, 기본 30). 근거(계산): 주기 1초면 30초마다 1줄. 장애 중 로그가 넘치지 않고, 요약 로그(10초)와 함께 보면 계속 실패 중인지 알 수 있다. 회복하면 INFO 1줄(연속 실패 수, 걸린 시간).
- 이력 큐 상한(D7): 10,000행(설정 `state-flush-event-queue-max`). 넘으면 가장 오래된 것부터 버리고 `flush_events_dropped` +1, WARN(위와 같은 간격). 2-b는 개수만 센다(`StateChangeBuffer.eventsDropped`). WARN은 2-c에서 저장기의 경고 간격과 함께 넣는다(사용자 결정). 근거(계산): ×20에서 상태 변화(= 이력 행) 약 3.9건/s → 10,000 ÷ 3.9 ≈ 2,560초, 약 43분(계산, ×20 실행에서 잰 값 아님, 진짜 공장 몫은 가정)의 DB 장애를 견딘다. 상한은 10,000 그대로 둔다(2026-12-09 사용자 결정).
  - 계산(복제, 발생기 설정값): ×20 = 복제 단위 2~20의 19단위. 설비 19×21 = 399대 × 0.97 Hz × 0.009 = 3.48건/s, 라인 몫(설비 status로 보냄) 19×7 = 133대 × 0.96 Hz × 0.002 = 0.26건/s. 합 3.74건/s. 발생기는 보낼 때마다 이 확률로 RUN↔IDLE을 바꾼다(코드 `tools/loadtest/loadgen.py:45,47,170-172`). 그래서 복제의 "바뀜"은 모두 상태 변화다.
  - 0.97·0.96 Hz와 0.009·0.002의 출처(측정): 리허설 run2 녹화(`C:\study\ontrack-evidence\2026-11-22-rehearsal\run2\mqtt.jsonl`, 3,301초)에서 장비마다 직전 메시지와 비교해 내용이 바뀐 비율(`msg_id`·시각 제외). 기록 `docs/plan/T3-XXX.md:21-29`.
  - 진짜 공장 설비 몫: 21대 × 약 1.0 Hz × 0.009 ≈ 0.19건/s 이하(가정: run2의 "내용 변화"에는 `current_body_no` 변화도 들어 있어 상태 변화는 이보다 적거나 같다). 진짜 공장 라인은 라인 토픽이라 이력을 만들지 않는다.
  - 이 숫자들은 발생기 설정과 리허설 비율로 계산한 것이다. 실제 ×20 실행에서 이력 행 수를 잰 값이 아니다(재측정 1에서 `flush_rows_event`로 잰다).
  - 처음 판(2026-12-09)의 "약 4.8건/s, 약 35분"은 계산 오류였다(532 × 0.009: Hz와 라인 몫의 비율 0.002를 빼먹음). 바로잡았다.
- 한 행 실패(`DataIntegrityViolationException` 계열, 길이 초과·CHECK 위반): PostgreSQL은 한 문장이 실패하면 트랜잭션 전체가 중단 상태가 된다. 그래서 롤백한 뒤 같은 주기 안에서 한 트랜잭션으로 행마다 savepoint를 걸고 다시 쓴다. 실패한 행만 savepoint로 되돌린다. 나머지는 커밋한다. 실패한 행은 `flush_rows_dropped` +1, ERROR(키, 표, 몇 번째, SQLState)는 "표:키"마다 처음 1번과 그 뒤 30번마다, 그 키가 본 묶음으로 돌아가면 다시 센다(2-c-2, 사용자 지시).
- **따로 쓰는 키(사용자 지시 "나").** 같은 키가 매 주기 실패하면 매번 "묶음 실패 → 롤백 → 행별 다시"를 타서 전체가 느려진다. 그래서 한 번 실패한 상태 키는 "따로 쓰는 키" 목록(`ConcurrentHashMap`)에 넣는다.
  - 다음 주기부터 본 묶음에서 뺀다. 본 묶음은 한 번에 커밋한다.
  - 본 묶음 뒤, **같은 트랜잭션 안에서** 따로 쓰는 키만 키마다 savepoint로 쓴다(2-c-2에서 바꿈, 처음 판은 "본 묶음 커밋 뒤 별도 트랜잭션"). 이번 주기에 그 키의 행이 모두 성공하면 목록에서 빼서 다음 주기부터 본 묶음으로 돌린다. 실패한 행은 버리고 `flush_rows_dropped` +1. 큐에 되돌리지 않는다: 값은 메모리에 있고, 그 키가 다시 바뀜으로 표시되면(정상 장비는 1초마다, 가정) 다시 쓴다.
  - 이력 행이 실패하면(같은 이력은 다시 써도 또 실패) 그 행은 버리고 `flush_rows_dropped` +1. 그 설비는 따로 쓰는 키가 되어 다음부터 이력도 본 묶음 밖에서 쓴다.
  - 주기당 커밋은 1번(본 묶음과 따로 쓰는 키가 같은 커밋).
  - 안전장치(2-c-2 B #27, 사용자 지시): 일시 오류·연결 오류가 아닌 묶음 전체 실패가 연속 3번(가정)이면 행마다 savepoint로 한 번 써서 범인 행을 가려낸다. 아래 "2-c-2 B 결과".
- 분류가 실제로 이렇게 오는지: 2-a에서 확인(아래 2-a 결과).

**정상 종료 (D38).** `TrackingRunner.stop()` 순서.
1. 구독 닫기(`subscriber.close()`).
2. 1초 판정 타이머를 멈추고 끝날 때까지 기다린다.
3. 저장 스레드를 멈추고 끝날 때까지 기다린다.
4. 마지막 저장 1번(동기). `drainStateChanges`가 `synchronized`라서 처리 중이던 `handleState`가 끝난 뒤에 꺼낸다.
5. 요약 줄을 마지막으로 1번 남긴다.
6. 요약 타이머를 멈춘다. 그 뒤 Spring이 DataSource를 닫는다(연결 닫기).
- 마지막 저장이 실패하면 ERROR에 남은 행 수를 남기고 끝낸다.
- 확인함(2-d 결과): Spring은 `SmartLifecycle.stop`을 DataSource를 닫기 전에 부른다. Paho `disconnect`는 마지막으로 꺼낸 메시지의 콜백이 끝나기를 기다리지 않는다. 그래서 1번 뒤에도 메시지 1건이 처리 중일 수 있고, 4번의 "처리 중이던 `handleState`가 끝난 뒤에 꺼낸다"는 그 콜백이 이미 잠금 안에 있을 때만 맞다.

**죽었을 때(kill, 전원)와 재시작 복구.** 마지막 성공 저장 뒤 바뀐 값이 DB에 없다. 평소 최대 1주기, DB 장애 중이면 장애가 시작된 때부터.

| 표 | 장비가 다시 보내는 칸 | OnTrack이 만드는 칸 | 빠졌을 때 |
| --- | --- | --- | --- |
| `equipment_state` | state, current_body_no, alarm_code, last_ts | state_since, `*_ms` 누적, COMM_LOST | 다음 status(1초 + retained)로 상태는 맞는다. 놓친 변화 S0→S1이 있으면, 다시 켠 뒤 S1을 받을 때 S0 구간이 그만큼 길게 쌓이고 S1 시작 시각이 늦어진다. 추가로 틀리는 폭은 최대 1주기(계산). 꺼져 있던 시간이 S0에 붙는 것은 지금도 같다(D-043) |
| `equipment_event` | - | 상태 변화 1행 | S0→S1 하나만 놓쳤으면 재시작 뒤 같은 변화가 새 ts로 다시 생긴다. S0→S1→S0처럼 짧게 갔다 온 변화는 영영 없다 |
| `line_state` | state, occupied, capacity, stop_reason, last_ts | COMM_LOST | 1초 안에 다시 맞는다. 끊김은 복구 뒤 판정 시간에 다시 판정한다 |
| `agv_state` | 위치, 노드, 배터리, order_id, loads, errors, last_header_id, last_ts | comm_lost | 다시 맞는다. `last_header_id`는 저장·복구에서만 쓰고 판단에 쓰지 않는다(코드: 읽는 곳 `JdbcTrackingRepository.java:179`, `AgvTracker.java:74`뿐) |
| 모든 상태 표 | - | `last_received_at` | 복구는 이 값을 쓰지 않고 복구 시각으로 덮는다(코드 `EquipmentTracker.java:72-75`) |

- 받아들일 수 있는 이유: 화면은 메모리를 읽는다(1.7). 상태 표는 재시작 때 쓰는 저장 지점이다. 상태 토픽은 retained + 1초 재전송이다(`interface.md:36`).
- 사건 표: 영향 없음.

**통신 끊김 판정.** 판정은 메모리 `lastReceivedAt`으로 한다(저장 방식과 무관). `batch` 모드에서는 `markCommLost`(트랜잭션 없음) → 메모리 → 바뀜 표시 → 알림. 재시작 판정 규칙(D-043)은 그대로.

**화면 조회.** 영향 없음(메모리를 읽음, 1.7). DB를 직접 읽는 도구만 바뀐다(4.2).

**동시성(AGENTS §5).** 바뀜 표시·따로 쓰는 키는 `ConcurrentHashMap`, 이력은 `ConcurrentLinkedQueue` + `AtomicInteger`. 메모리 레코드는 바뀌지 않는 record. 쓰기와 꺼내기는 서비스 잠금(`synchronized`) 안, DB 쓰기는 잠금 밖. `flush()`는 `synchronized`(주기 저장과 종료 저장이 겹치지 않게). 서버 여러 대는 여전히 안 된다(D-049).

**설정 (D36).**
- `ontrack.tracking.state-write-mode: ${TRACKING_STATE_WRITE_MODE:immediate}` (`immediate` | `batch`). 다른 값이면 시작하지 않는다. 실행 중에는 바꾸지 않는다.
- `state-flush-interval: 1s`, `state-flush-event-queue-max: 10000`, `state-flush-warn-every: 30`.
- 기본값 `immediate`. 재측정 1에서 통과하면 한 줄 PR로 `batch`로 바꾼다(그때 `TrackingSubscriptionTest:84-98`처럼 넣자마자 DB를 보는 테스트를 함께 고친다). 이유: 같은 날 두 방식을 환경 변수 하나로 번갈아 잰다. 기존 동작과 테스트가 그대로다. 바로 되돌릴 수 있다.

**관측 (D37).** 요약 줄 맨 끝(`broker_dropped_inc` 뒤)에 더한다. 기존 키의 순서·이름·뜻과 지연 정의(처리 시작 시각 − ts)는 바꾸지 않는다.
```
state_write_mode=immediate|batch flush_n= flush_ok= flush_fail= flush_fail_transient= flush_fail_nontransient=
flush_fail_other= flush_fail_streak= flush_rows_equip= flush_rows_line= flush_rows_agv= flush_rows_event=
flush_rows_dropped= flush_events_dropped= flush_keys_separate= flush_pending= flush_pending_events=
flush_ms_sum= flush_ms_max= save_lat_n= save_lat_max_s= save_lat_b=…
```
- `flush_fail_streak`, `flush_keys_separate`, `flush_pending`, `flush_pending_events`는 지금 값(누적 아님). 나머지는 누적(D19). `immediate` 모드에서는 `flush_*`·`save_lat_*`가 0(`save_lat_max_s=-`).
- `flush_n`은 **DB를 부른 flush만** 센다(= `flush_ok` + `flush_fail`). 바뀐 것이 없어 DB를 부르지 않은 flush는 세지 않는다. 그래서 `flush_n`이 주기 수보다 적으면 그 사이 바뀐 것이 없던 주기가 있었다는 뜻이다. 한 행 실패로 행마다 다시 쓴 주기도 1번으로 센다(2-c-2 A). 안전장치(#27, 예정)가 들어가면 가려낸 주기도 1번으로 센다.
- `save_lat`(저장까지의 지연) = 커밋한 시각 − **처음 바뀜 표시 시각**, 커밋한 상태 행마다. 칸 경계는 D24와 같다. `last_received_at`으로 재지 않는 이유: 끊김으로 바뀐 행은 그 시각이 옛 값이라 지연이 크게 잘못 나온다. 실패 뒤 다시 쓴 행은 기다린 시간이 들어간다.
- **`batch` 모드에서 `ok_state`의 뜻이 "커밋까지"에서 "메모리 반영까지"로 바뀐다**(사용자 승인). 키 이름은 그대로이고, `state_write_mode`로 어느 뜻인지 줄에 보인다. `fail_state`는 저장 실패를 세지 않는다(저장 실패는 `flush_fail`). 검산식은 그대로 맞는다.
- `ingest_log.py`가 깨지지 않는지(코드): 모르는 키는 무시하고 `REQUIRED`와 `rej_[A-Z]…`만 센다(`tools/loadtest/ingest_log.py:84-89`). 그래서 새 키 이름은 `rej_`·`fail_`로 시작하지 않고, 값은 비우지 않으며(없으면 `-`) 공백을 넣지 않는다. 2-d에서 새 키가 든 줄을 읽는 테스트를 `test_ingest_log.py`에 더한다.

**목표의 정의.** "p99 ≤ 1초, 최대 < 5초"는 지금처럼 **처리 지연(`lat_*`, 처리 시작 시각 − ts)**에 대한 것이다. 저장까지의 지연(`save_lat_*`)은 판정에 넣지 않고 따로 보고한다.
- `save_lat` 기대 범위(계산, 실패 없을 때): 0초 초과, **주기 + 직전 저장 시간 + 이번 저장 시간 이하**. 표시 직후에 꺼내기가 끝났다면 다음 꺼내기까지 "주기 + 직전 저장 시간"(고정 지연)을 기다리고, 그 뒤 이번 저장이 끝나야 커밋된다. 주기 1초, 저장 시간이 주기보다 충분히 짧으면 약 1초 안팎이다. 저장 시간은 재측정 1에서 잰다(`flush_ms_*`).
- 실패 뒤 다시 쓴 행과 따로 쓰는 키는 이 범위를 넘을 수 있다. 그때는 `flush_fail`·`flush_keys_separate`와 같이 본다.

**바꿀 파일과 클래스.**

| 파일 | 새/변경 | 책임 | PR |
| --- | --- | --- | --- |
| `repository/TrackingRepository` | 변경 | default `saveEquipmentStates`, `saveEquipmentEvents`, `saveLineStates`, `saveAgvStates`(기본은 저장 안 함. 테스트의 익명 구현을 고치지 않음) | 2-a |
| `repository/JdbcTrackingRepository` | 변경 | 위 4개를 `batchUpdate`로. SQL 문자열을 상수로 빼서 한 건 저장과 같이 씀 | 2-a |
| `service/StateWriteMode` | 새 | `IMMEDIATE`, `BATCH`, 설정 값 읽기 | 2-b |
| `service/StateChangeBuffer` | 새 | 바뀜 표시(키 + 처음 표시 시각), 이력 큐와 상한, 꺼내기·다시 넣기 | 2-b |
| `service/StateBatch` | 새 | 한 번 꺼낸 묶음(행 + 표시 시각, 이력). 바뀌지 않는 record | 2-b |
| `service/TrackingService` | 변경 | `handleState`, `markCommLost`, `drainStateChanges`, `requeueStateChanges`. 상태 분기는 "바로 저장 / 표시" 중 하나. `handle`·`checkCommLost`는 그대로(`handle` 본문은 `process()`로 옮김, 동작 같음) | 2-b |
| `service/StateFlusher` | 새 | 주기 저장, `TransactionTemplate` 한 커밋, 한 행 실패와 따로 쓰는 키, 다시 넣기, 종료 저장 | 2-c |
| `service/StateFlushStats` | 새 | flush 개수·시간·밀린 수, `save_lat` 히스토그램(`LatencyHistogram` 재사용) | 2-c |
| `config/TrackingRunner` | 변경 | 모드에 따라 입구 선택, 시작(복구 → flusher → 판정 → 구독)·종료 순서 | 2-d |
| `config/TrackingConfig`, `application.yml` | 변경 | 설정 4개, 빈 연결 | 2-d |
| `service/IngestStats` | 변경 | 줄 끝에 새 키 | 2-d |
| `docs/measure/ingest-stats-log.md`, `tools/loadtest/test_ingest_log.py` | 문서·테스트 | 형식, 새 키 파싱 테스트 | 2-d |
| `docs/adr/0024-state-batch-save.md` | 문서 | ADR(부록 A) | 재측정 1 뒤 문서 PR |

**스키마 변경.** 필요 없다. 기존 표와 UNIQUE를 그대로 쓴다. 이력 표는 `UNIQUE(equip_id, at, to_state)` + `DO NOTHING`이라 같은 행을 다시 보내도 결과가 같다(코드 `JdbcTrackingRepository.java:138-144`).

**PR별 먼저 쓸 실패 테스트와 끝난 기준.**

| PR | 먼저 쓸 실패 테스트 | 끝난 기준 |
| --- | --- | --- |
| 2-a | `JdbcStateBatchPostgresTest`: 묶음 정상(`loadAll` 왕복), 같은 묶음 두 번, 한 묶음에 같은 키 두 번, 빈 목록, 한 행 길이 초과·CHECK 위반의 예외 종류와 SQLState, 롤백 뒤 행 0 | Postgres 테스트와 전체 테스트 통과. 앱 동작은 바뀌지 않음(아직 아무도 부르지 않음). 예외 종류 결과를 이 파일에 적음 |
| 2-b | `StateChangeBufferTest`, `TrackingServiceBatchTest`: 상태 3종 → 꺼내면 3행, 같은 장비 두 번 → 1행, 같은 msg_id 두 번 → 중복·표시 1번, 끊김 판정 → 표시 + 이력 1, 꺼낸 뒤 새 값 → 다음에 새 값, 이력 상한 넘침 → 오래된 것 버림 + 카운트, `immediate`면 표시 0, `handleState`가 트랜잭션·커넥션 없이 돈다(DB 멈춤 가짜) | 단위 테스트와 전체 테스트 통과. `immediate`에서 기존 테스트를 하나도 바꾸지 않음 |
| 2-c | `StateFlusherTest`(가짜 저장소): 정상 1커밋, 바뀐 것 없으면 DB를 부르지 않음, 일시 실패 → 다음 주기에 같은(또는 더 새) 값, WARN 첫 번째·30번마다, 이력 큐 상한과 이력을 버릴 때의 WARN(저장기와 같은 간격, `eventsDropped` 증가를 보고 남김, 2-b에서 미룸). **한 키가 10주기 연속 실패해도 나머지 행은 매 주기 한 번의 묶음으로 저장된다**(본 묶음 호출 수 = 주기 수, 본 묶음에 그 키 없음). 따로 쓰는 키가 성공하면 다음 주기 본 묶음으로 돌아감. `StateFlusherPostgresTest`: 3행 중 1행 길이 초과 → 2행 저장 + 1행 실패 카운트(savepoint, NESTED 동작 확인) | 테스트 통과. 아직 Runner에 연결하지 않음 |
| 2-d | `TrackingRunnerStateFlushTest`: `batch`에서 메시지 → `stop()` → DB에 마지막 값, 구독 닫기가 마지막 저장보다 먼저, `immediate`에서 기존 순서 그대로, 설정 값이 틀리면 시작 실패. **DB가 멈춰도 `batch` 모드의 상태 처리와 끊김 판정은 계속된다**(Spring 컨텍스트, 커넥션을 빌리지 않음, D33 가정 확인, 2-b에서 미룸). 요약 줄 키 순서. `test_ingest_log.py` 새 키 | 전체 테스트 통과. ×1 실제 앱 `batch` 모드에서 `flush_n`이 주기마다 약 +1, sampler로 상태 표가 1주기 안에 갱신됨. 문서·ADR 포함 |

2-c·2-d가 리뷰 15분을 넘으면 2-d에서 문서를 떼어 PR 5개로 한다. → 2-c는 셋(2-c-1, 2-c-2 A, 2-c-2 B)으로 나눴고, 2-d에서는 ADR을 떼어 재측정 1 뒤 문서 PR로 보낸다(형식 문서 `ingest-stats-log.md`는 2-d에 넣었다).

**테스트 목록 (모든 조각 합).**
- 정상: 상태 3종 → 아직 DB 없음 → flush 1번 → 커밋 1번에 3행.
- 같은 메시지 두 번: msg_id가 다른 같은 장비 두 번 → 1행. 같은 msg_id 두 번 → 중복, 표시 1번.
- 바뀜 표시 경합: 가짜 저장소가 꺼낸 뒤 커밋 전에 래치로 멈춘 사이 새 메시지 → 다음 flush에 새 값. 1,000건을 넣는 동안 1ms마다 flush하고 끝에 종료 저장 → 모든 키에서 DB 값 = 메모리 값.
- 묶음 실패와 다시 하기: 일시 예외 1번 → 다음 주기 성공, 그 사이 새 값이면 새 값만. 처음 표시 시각 유지(`save_lat`에 기다린 시간). `flush_fail`·연속 실패 수·WARN 횟수.
- 한 행 실패: Postgres 3행 중 1행 길이 초과 → 2행 저장, 1행 카운트, ERROR 1번. 10주기 연속 실패 테스트(위 2-c).
- 종료 때 남은 것 쓰기: 메시지 → `stop()` → DB에 마지막 값. 마지막 저장 실패 → ERROR에 남은 수.
- 설정을 끈 경우(`immediate`): 기존 테스트 전체가 바뀌지 않고 통과(`StateLatencyTrackingTest.saveSqlFailureIsNotRecorded` 포함), 표시 0, flusher 없음.

**확인 필요.**
- 배치 실패가 `DataIntegrityViolationException`으로 오는지, SQLState를 꺼낼 수 있는지 → 2-a 결과.
- Boot 트랜잭션 관리자에서 NESTED(savepoint)가 되는지 → 2-c.
- `@Transactional`이 시작할 때 커넥션을 잡는다는 전제 → 2-d 결과: 그렇다(풀이 DB가 꺼진 것을 안 뒤). "DB를 꺼도 batch 모드의 상태 처리와 끊김 판정은 계속된다"도 확인했다.
- `SmartLifecycle.stop`이 DataSource 닫기 전인지 → 2-d 결과: 그렇다. Paho `disconnect`가 처리 중 콜백을 기다리는지 → 2-d 결과: **끝까지 기다리지 않는다**(종료 때 상태 메시지 최대 1건이 저장되지 않을 수 있다).
- 일시·연결 오류 때 실제로 어떤 예외가 오는지(#27의 전제) → 2-d 결과: DB를 끄면 `CannotCreateTransactionException`(SQLState `08001`), 끈 직후 1번은 `TransactionSystemException`(롤백 실패). 응답 없이 멈춘 경우와 `TransactionSystemException`의 사슬은 아직 확인 필요.
- ×20에서 batch 한 번이 얼마나 걸리는지 → 재측정 1.

**2-a 결과 (#19, 2026-12-09).**
- 저장소: `TrackingRepository`에 default `saveEquipmentStates`·`saveEquipmentEvents`·`saveLineStates`·`saveAgvStates`(기본은 저장 안 함). `JdbcTrackingRepository`는 SQL 4개를 상수로 빼서 한 건 저장과 `batchUpdate`가 같이 쓴다. 빈 목록이면 DB를 부르지 않는다.
- 배치 실패의 예외 종류 (확인함, `JdbcStateBatchPostgresTest`, Testcontainers `postgres:17`, 트랜잭션 관리자 `JdbcTransactionManager`). 한 번 사슬을 출력해 본 결과(출력 줄은 지움):
  - 길이 초과(`agv_state.last_node_id` 41자): `DataIntegrityViolationException` → cause `java.sql.BatchUpdateException`(SQLState `22001`, `getNextException` = `PSQLException` `22001`) → cause `PSQLException` `22001` "value too long for type character varying(40)".
  - CHECK 위반(`line_state` occupied > capacity): 같은 모양, SQLState `23514`, 메시지에 제약 이름 `ck_line_state_occupancy`.
  - 그래서 2-c의 "한 행 실패" 판정은 `DataIntegrityViolationException`으로 하고, SQLState는 cause 사슬의 `SQLException`에서 꺼낸다(맨 바깥 Spring 예외에는 없다).
  - 같은 트랜잭션에서 먼저 쓴 다른 표의 행도 함께 롤백된다(테스트로 고정). 그래서 한 행 실패 뒤에는 묶음 전체를 다시 써야 한다(D35).
  - `BatchUpdateException` 메시지에 실패한 항목 번호가 나오지만("배치 항목 1", 드라이버가 한국어로 냄) 언어에 따라 바뀌므로 쓰지 않는다. 범인 행은 savepoint로 행별로 다시 써서 찾는다(D35).
- 테스트: 위 6개 + 기존 `JdbcTrackingRepositoryTest` 10개 통과(건너뜀 0). 백엔드 전체 결과는 PR 본문에 적는다.

**2-b 결과 (#22, 2026-12-09).**
- 새 클래스: `StateWriteMode`(`IMMEDIATE` 기본, `BATCH`), `StateChangeBuffer`, `StateBatch`(`Marked<T>` = 행 + 처음 표시 시각). `TrackingService`에 batch 입구 4개와 모드를 받는 생성자. 설정·Runner 연결은 2-d라 앱은 아직 `immediate`로만 돈다(새 입구를 부르는 곳은 테스트뿐).
- 계획과 다르게 한 것(사용자 승인): ① `handle` 본문을 `process()`로 옮김(D33) ② 이력 큐를 Deque + 작은 잠금으로(D31) ③ 테스트 3개 추가(아래).
- 테스트: `StateChangeBufferTest` 4개, `TrackingServiceBatchTest` 10개. 계획의 2-b 목록 + 결정적 끼어들기, immediate에서 batch 입구를 부르면 예외, `handleState`에 사건 토픽이면 예외, 같은 메시지를 두 입구에 넣으면 요약 줄이 같음. batch 서비스의 가짜 저장소는 "DB 멈춤"(저장을 부르면 예외)이다.
- 순서 검증: `drainKeys`를 일부러 "메모리 읽기 → 표시 지우기"로 뒤집어 돌렸다. 여러 스레드 테스트는 6번 중 1번만 실패했다(틈이 좁다). 그래서 메모리를 읽은 직후 새 값이 들어오는 순간을 일부러 만드는 결정적 테스트를 더했고, 뒤집으면 항상 실패, 되돌리면 통과했다.
- 미룬 것: 커넥션 확인은 2-d, 이력을 버릴 때의 WARN은 2-c.

**2-c 나누기 (2026-12-09 사용자 결정).** 2-c를 한 번에 만들어 보니 약 1,270줄(본 코드 약 500 + 테스트 약 770)이라 리뷰 15분을 넘었다. 그래서 2-c-1(#24, 가짜 저장소로 보는 부분)과 2-c-2(#25, Postgres로 보는 부분)로 나눴다. 나누기 전 전체 작업은 로컬 브랜치 `wip/24-state-flusher-full`(push 안 함)에 보관했다.

**2-c-1 결과 (#24, 2026-12-09).**
- 새 클래스: `StateFlusher`(`flush`, 주기용 `flushScheduled`, 종료용 `flushFinal`), `StateFlushStats`. `StateChangeBuffer`·`TrackingService`에 밀린 수를 읽는 메서드(`pendingKeys`·`pendingEvents`, `pendingStateKeys`·`pendingStateEvents`)만 더했다. Runner·설정 연결은 2-d라 새 코드를 부르는 곳은 테스트뿐이다.
- `flush` 한 번: `drainStateChanges`(서비스 잠금 안, 메모리만) → 잠금 밖에서 `TransactionTemplate` 한 트랜잭션으로 이력 → 설비 → 라인 → AGV → 커밋 1번. 빈 표는 부르지 않는다. 바뀐 것이 없으면 DB·트랜잭션을 부르지 않는다. `flush`는 `synchronized`라 주기 저장과 종료 저장이 겹치지 않는다.
- 묶음 전체 실패: `requeueStateChanges`로 되돌림(처음 표시 시각 그대로, 이력은 큐 앞). 종류는 `IngestStats.classify`. WARN은 연속 실패 1번째와 그 뒤 30번마다(1, 31, 61…), 회복하면 INFO(`streak`, `failed_for`). 이력을 버릴 때의 WARN(2-b에서 미룸)도 같은 간격이다: 버린 수가 는 flush가 연속된 수로 세고, 한 번 끊기면 다시 센다.
- **2-c-1의 한계:** 한 행 실패(`DataIntegrityViolationException`)도 묶음 전체 실패로 다룬다. 늘 실패하는 행이 하나 있으면 묶음 전체가 매 주기 실패한다. 2-c-2(#25)에서 행별 savepoint와 따로 쓰는 키로 고친다. 앱은 아직 이 코드를 부르지 않으므로 영향이 없다.
- `save_lat`: 커밋에 성공한 뒤 상태 행마다 기록한다(커밋 시각 − 처음 표시 시각). 이력 행은 넣지 않는다. `flush_ms`는 `System.nanoTime`으로 잰다.
- 테스트: `StateFlusherTest` 10개(가짜 저장소·가짜 트랜잭션 관리자). 정상 1커밋, 바뀐 것 없으면 DB를 부르지 않음, 일시 실패 뒤 새 값만 + 기다린 시간이 `save_lat`에, WARN 1·31번째와 회복 INFO, 실패 중 이력 순서, `flush` 동시 호출, 저장 중 들어온 새 값(서비스를 막지 않음), 이력 버림 WARN, 종료 저장 성공·실패.
- 일부러 틀리게 바꿔 본 검증: 되돌리기를 빼면 5개 실패, `synchronized`를 빼면 동시 호출 테스트 실패, WARN을 매번 남기면 2개 실패. 되돌린 뒤 통과.
- 확인 필요 2(NESTED)는 나누기 전 작업에서 Postgres 테스트로 "동작함"을 확인했다(`JdbcTransactionManager` + `postgres:17`). 그 테스트는 2-c-2에 들어간다.
- 2-c-2로 넘긴 것(사용자 승인 12-09): 따로 쓰는 키는 같은 트랜잭션의 savepoint로 쓴다(주기당 커밋 1번, 처음 판의 "별도 트랜잭션" 대체). 이력 행이 실패하면 버리고 그 설비를 따로 쓰는 키로. 실패한 상태 행은 큐에 되돌리지 않고 다음 표시 때 다시 쓴다. 한 행 실패 ERROR와 이력 버림은 처음 1번 + 30번마다 + 돌아가면 다시 셈. `flush_n` 정의와 재시작 때 이력이 한 번 더 기록될 수 있는 한계를 문서에 적는 것. 여기까지가 2-c-2 A(#25)다. 일시 오류가 아닌 실패 연속 3번(가정, 설정)이면 행별로 가려내는 안전장치는 2-c-2 B(#27, 예정)로 넘겼다.

**2-c-2를 A/B로 나눈 이유 (2026-12-10 사용자 결정).** 안전장치의 임계값 3과 일시·연결 오류 판정 목록이 측정이 아니라 가정이다. 그래서 2-d의 "DB가 멈춰도" 테스트에서 실제 예외를 확인한 뒤 넣기로 했다. 나누기 전 전체 patch와 변이 스크립트는 `C:\study\ontrack-evidence\2026-12-10-state-flusher\`(`2c2-full.patch`, `mutate2.py`), 로컬 브랜치 `wip/25-state-flusher-rows-full`에 있다.

**2-c-2 A 결과 (#25, PR #28, 2026-12-10 머지).**
- `StateFlusher`에 더한 것: 한 행 실패 처리, 따로 쓰는 키, ERROR 간격. `StateFlushStats`에 `rowsDropped`(`flush_rows_dropped`), `keysSeparate`(`flush_keys_separate`). 2-c-1과 같이 새 코드를 부르는 곳은 테스트뿐이었다(연결은 2-d).
- 한 행 실패(`DataIntegrityViolationException`): 본 묶음이 이것으로 실패하면(이미 롤백됨) 같은 주기 안에서 한 트랜잭션으로 행마다 savepoint(`PROPAGATION_NESTED`)를 걸어 다시 쓴다. 실패한 행만 버리고 나머지는 커밋한다. 다시 쓸 때는 이미 떼어 낸 키의 행도 함께 쓴다(빠뜨리면 그 행을 잃는다. 일부러 빼 본 검증 M9로 찾음).
- **행 실패로 보는 범위는 `DataIntegrityViolationException`뿐이다.** 그 밖의 예외는 묶음 전체 실패로 처리해 되돌린다. 그래서 제약 위반이 아닌 이유로 한 행이 계속 실패하면 묶음 전체가 계속 실패할 수 있다(B가 들어가기 전까지).
- 따로 쓰는 키(사용자 승인 12-09): 같은 트랜잭션의 savepoint로 쓴다. 이유: 주기당 커밋이 1번으로 남는다(PR2의 목적), 한 행 실패 때의 "행마다 savepoint" 코드를 그대로 쓴다, 설비 상태와 그 이력이 같은 커밋이라는 규칙이 따로 쓰는 키에도 지켜진다. 감수: 따로 쓰다가 연결이 끊기면 본 묶음도 롤백된다(그런 오류면 별도 트랜잭션이어도 다음 커밋이 같이 실패한다, 가정). 테스트: 10주기에 커밋 10번, 롤백 1번(첫 주기 본 묶음만).
- 이력 행 실패(사용자 승인 12-09): 버리고 센다. 큐로 되돌리지 않는다(같은 행은 다시 써도 같이 실패해 큐만 막는다). 그 설비는 따로 쓰는 키가 되어 다음부터 이력도 본 묶음 밖에서 쓴다(`alarm_code`처럼 상태 행과 이력 행이 같은 값으로 함께 실패할 수 있다).
- 이번 주기에 그 키의 행이 모두 성공하면 본 묶음으로 돌아간다. 한 행 실패 때는 행마다 따로 판정하므로 설비 상태 행만 실패하고 그 이력은 커밋될 수 있다. 묶음 전체가 실패하면 둘 다 롤백된다(테스트로 확인).
- ERROR 간격(사용자 지시 12-09): "표:키"마다 처음 1번과 그 뒤 30번마다(`warnEvery`와 같은 값). 그 키가 본 묶음으로 돌아가면 수를 지우고 다시 센다. 이력 행도 같다(`equipment_event:설비`). 줄에 `count=`(몇 번째)를 넣었다. 남기지 않은 실패도 `flush_rows_dropped`로는 센다.
- 한계를 이 절 아래의 "남는 위험"과 부록 A ADR 초안 "한계"에 적었다. `flush_n`의 뜻을 "관측" 절에 적었다.
- 계획과 다르게 한 것(사용자 승인 12-09): 따로 쓰는 키를 별도 트랜잭션 대신 같은 트랜잭션 savepoint로. 실패한 상태 행은 큐에 되돌리지 않고 그 키가 다시 표시될 때 다시 쓴다(정상 장비는 1초마다 다시 보내므로 사실상 다음 주기, 가정. 보내지 않는 장비는 끊김 판정 때). 떼어 낸 설비 키는 이력도 따로.
- 확인 필요 2(NESTED): 동작함. `JdbcTransactionManager` + `postgres:17`에서 savepoint 안 실패가 그 부분만 되돌리고 바깥 트랜잭션은 커밋된다(테스트).
- 테스트: `StateFlusherPostgresTest` 9개(NESTED 확인, 3행 중 1행 길이 초과, ERROR 1·31번째와 돌아간 뒤 다시 셈, 이력 행 ERROR와 다시 셈, 10주기 연속 실패, 정상이 되면 돌아감, 행마다 다시 쓸 때 따로 쓰는 키 포함, 떼어 낸 설비의 이력도 따로, 같은 커밋).
- 일부러 틀리게 바꿔 본 검증 7개 모두 테스트가 잡았다: M2 떼어 내기 끔, M3 돌려보내기 안 함, M4 savepoint 없이 행마다, M5 ERROR 매번, M5b 돌아가도 다시 안 셈, M8 떼어 낸 설비 이력을 본 묶음에, M9 행마다 다시 쓸 때 따로 쓰는 키 빠뜨림.
- 백엔드 전체: 1,305개, 실패 0, 건너뜀 45(masterdata·plan·user 모듈, 2-c-1 때와 같은 수).

**2-c-2 B 결과 (#27, 2026-12-11, PR 전).** 브랜치 `feat/27-flusher-rollback-fail`(main `df244b4`에서 시작). 나누기 전 작업(`5dbdc86`)에서 안전장치 부분만 옮기고, DB를 끄는 측정으로 판정을 고쳤다.
- 안전장치(사용자 지시 12-09): 일시 오류·연결 오류가 아닌 묶음 전체 실패가 연속 `isolateAfter`번(기본 3, **가정**: 1~2번은 우연일 수 있고 주기 1초면 약 3초 안에 떼어 낸다, 잰 값 아님)이면, 그 주기에 행마다 savepoint로 한 번 써서 범인 행을 가려낸다. 가려내면 그 키를 떼어 내고 나머지는 커밋한다(결과는 성공). 행마다 쓰기도 통째로 실패하면 되돌리고 다음 주기에 다시 한다.
- "일시 오류·연결 오류" 판정(`isTransientOrConnection`, 예외 사슬 전체): `TransientDataAccessException`, `DataAccessResourceFailureException`, `CannotCreateTransactionException`, `TransactionTimedOutException`, JDBC `SQLTransientException`·`SQLRecoverableException`·`SQLNonTransientConnectionException`, SQLState `08xxx`(연결)·`57014`(문장 시간 초과)·`57P0x`(서버 종료 중). 이런 실패는 연속을 끊는다. 예외 종류와 SQLState로만 판정한다. 메시지 문자열은 보지 않는다(드라이버 언어마다 다르다).
- **고친 것: `TransactionSystemException`이면 `getApplicationException()` 사슬도 같은 규칙으로 본다.**
  - 측정(2026-12-11, 임시 `postgres:17` 컨테이너를 끄기 50번 = `docker stop`·`docker kill`·Testcontainers stop × 저장 주기 200ms·1,000ms, HikariCP 7.0.2 + pgjdbc 42.7.14 + `JdbcTransactionManager`): 저장 실패 192건 중 150건은 `CannotCreateTransactionException`(SQLState `08001`·`08003`), 42건은 `TransactionSystemException`("롤백 실패")이었다.
  - 그 42건은 모두 `getCause()` 쪽이 `SQLException`(SQLState 없음, 풀이 닫아 버린 커넥션)뿐이고, 진짜 원인은 `getApplicationException()` 쪽에만 있었다(`DataAccessResourceFailureException` ← SQLState `08006`, `docker stop`에서는 `57P01`도). 고치기 전 판정은 42건 모두 "일시·연결 오류 아님"이었다. 2-d 결과의 "확인 필요"(롤백 실패의 사슬에 `08xxx`가 있는지)의 답이다: `getCause()` 사슬에는 없다.
  - 고치기 전의 영향: DB를 끌 때마다 연속 수가 1 올라간다. 바로 뒤 실패가 `CannotCreateTransactionException`이라 0으로 돌아가므로 기본값 3에서는 안전장치까지 가지 않았다(측정: 따로 쓰는 키 0). `isolateAfter`가 1이면 DB가 꺼졌을 때 행마다 쓰기를 시도한다(테스트로 확인).
- **원인(`getApplicationException()`)이 없는 `TransactionSystemException`**(그리고 `getCause()` 사슬도 위 목록에 안 걸림): 일시·연결 오류로 보지 않는다. 실패로 세고(연속 수 +1), WARN을 따로 남긴다(`tx_no_cause_count=`, 처음 1번과 그 뒤 30번마다, 성공하면 다시 센다). 커밋 실패처럼 `getCause()`에 `08xxx`가 있으면 지금처럼 연결 오류다.
- 가정으로 남은 것: SQLState `57014`는 한 번도 오지 않았다(끄기 50번, pause 8번에서 0건. 지금 설정에는 문장을 취소하는 시간 초과가 없다). `57P0x` 중 본 것은 `57P01`뿐이다(`docker stop`에서, `getApplicationException()` 쪽). `57P02`·`57P03`은 못 봤다. 임계값 3도 가정이다.
- 연속 수는 성공, 일시·연결 오류, 가려내기를 한 번 해 본 뒤에 0이 된다. 그래서 가려내기가 실패해도 다음 가려내기는 다시 3번 뒤다.
- 행마다 쓸 때는 일시·연결 오류만 밖으로 던지고(통째 실패), 그 밖의 예외는 `DataIntegrityViolationException`이 아니어도 그 행의 실패로 본다. 감수: 코드 오류로 모든 행이 실패하면 모든 키가 따로 쓰는 키가 되고 ERROR가 남는다.
- 테스트.
  - `StateFlusherDbDownPostgresTest` 4개(새 파일, 테스트마다 임시 컨테이너 + HikariCP): 쓰는 도중 DB를 끄면 롤백 실패가 오고 안전장치를 타지 않는다, 정상, 같은 묶음을 두 번 써도 결과가 같다, 빈 묶음. 컨테이너를 멈추는 장치는 테스트의 저장소 하위 클래스에만 있다. `DriverManagerDataSource`로는 "롤백 실패" 모양이 나오지 않아 풀을 쓴다.
  - `StateFlusherPostgresTest` +6개: 옮겨 온 안전장치 5개(3번째에 가려냄, 일시·연결 오류는 안 탐, 일시 오류가 끼면 다시 셈, 행마다 쓰기도 실패하면 되돌림, 횟수 설정) + 원인 없는 `TransactionSystemException`을 연속 실패로 셈.
  - `StateFlusherTest` +9개: 판정 6개(연결 오류인 `applicationException`, SQLState만 있는 경우, 제약 위반, 원인 없음, 메시지로 판정하지 않음, 겹치거나 서로 가리키는 사슬) + WARN 3개(1번째·31번째, 다른 실패에는 안 남김, 성공하면 다시 셈).
  - 먼저 실패를 봤다: 고치기 전 코드에서 38개 중 7개 실패(DB 끄기 테스트는 "안전장치" WARN 1줄이 남아서 실패).
  - 일부러 틀리게 바꿔 본 검증 4개 모두 테스트가 잡았다: `getApplicationException()`을 안 봄(4개 실패), 원인 없음 WARN을 매번 남김(3개), 원인이 없으면 연결 오류로 봄(4개), 성공해도 WARN 수를 안 지움(1개).
  - DB 끄기 테스트를 5번 더 돌려 5번 모두 통과했다(매번 "롤백 실패" 모양이 나왔다).
- 하지 않은 것: `isolateAfter`의 설정 연결(앱은 기본값 3으로 돈다. 3이 가정이라 설정으로 열 근거가 없다. 열지는 #34에서 정한다). 로그의 `type=`은 연결 오류여도 `OTHER`다(`IngestStats.classify`는 바꾸지 않음, #33).
- **따로 낸 이슈 #32(이번에 고치지 않음):** 쓰는 도중 DB가 응답 없이 멈추면(`docker pause`) 예외가 오지 않고 저장 스레드가 기다린다(측정: 90초 내내, 그 이상은 재지 않음). 소켓 읽기·쿼리·트랜잭션 시간 초과가 모두 없다. 판정 규칙으로 풀 수 있는 일이 아니다.

**2-d 결과 (#29, 2026-12-10).**
- 설정 4개(`application.yml`, 환경 변수): `state-write-mode`(`TRACKING_STATE_WRITE_MODE`, 기본 `immediate`), `state-flush-interval`(`TRACKING_STATE_FLUSH_INTERVAL`, `1s`), `state-flush-event-queue-max`(`TRACKING_STATE_FLUSH_EVENT_QUEUE_MAX`, `10000`), `state-flush-warn-every`(`TRACKING_STATE_FLUSH_WARN_EVERY`, `30`).
  - `state-write-mode`는 정확히 `immediate` 또는 `batch`만 받는다(`StateWriteMode.fromConfig`). 대문자·빈 값도 시작 실패다. 이유: 오타가 조용히 기본값이 되면 재측정에서 다른 방식을 재게 된다.
  - 나머지 3개의 범위 검사(주기 > 0, 상한 ≥ 1, 간격 ≥ 1)는 `batch`일 때만 걸린다. 그 값을 쓰는 객체를 `batch`일 때만 만들기 때문이다. 형식 오류(숫자·기간이 아님)는 두 방식 모두 시작 실패다(Spring 변환).
- 연결: `TrackingConfig`가 `batch`일 때만 `StateChangeBuffer`와 `StateFlusher`를 만든다. `TrackingRunner`는 저장기를 받으면 `batch`다. 서비스의 방식과 저장기가 맞지 않으면 생성 때 예외다(`batch` 서비스에 저장기가 없으면 바뀜 표시가 영영 DB로 가지 않는다). 이를 위해 `TrackingService.stateWriteMode()`를 더했다.
  - 입구: 상태 토픽(`IngestStats.kindOf` = STATE) → `handleState`, 사건 → `handle`, 1초 판정 → `markCommLost`.
  - 시작: 복구 → (재동기화 since 준비) → 저장 스레드 `tracking-state-flush`(`scheduleWithFixedDelay`) → 판정 타이머 → 요약 타이머 → 구독. `batch`로 뜨면 INFO `상태 저장 방식 state_write_mode=batch state_flush_interval_ms=…` 1줄.
  - 종료(D38): 구독 닫기 → 판정 타이머 `shutdown` + 끝날 때까지 기다림 → 저장 스레드 같음 → `flushFinal` → 요약 줄 1번(요약 로그를 켰을 때만) → 요약 타이머 멈춤. 기다림은 최대 10초(가정: 묶음 저장 한 번은 이보다 짧다, 재측정 1의 `flush_ms_max`로 확인), 넘으면 WARN 뒤 계속한다. `shutdownNow`가 아니라 `shutdown`인 이유: 돌고 있는 저장을 인터럽트하면 그 저장이 실패한다.
  - `immediate`: 입구·판정·종료 순서의 코드를 바꾸지 않았다(저장기가 없으면 기존 가지를 탄다). 기존 테스트는 한 줄도 바꾸지 않았다.
- 요약 줄(D37): `broker_dropped_inc` 뒤에 `state_write_mode`와 `flush_*` 18개, `save_lat_n`·`save_lat_max_s`·`save_lat_b`. `immediate`에서도 모두 적고 값은 0(`save_lat_max_s=-`)이다. 형식 문서 `docs/measure/ingest-stats-log.md` 2.4.
  - 저장 방식을 받지 않는 옛 `IngestStats` 생성자(테스트가 쓴다)는 새 키를 붙이지 않는다. 기존 테스트(`…endsWith(" broker_dropped=- broker_dropped_inc=0")`)를 바꾸지 않으려고 이렇게 했다. 앱은 늘 새 생성자를 쓴다.
  - `batch`에서 종료 때 남기는 마지막 요약 줄은 주기 줄과 같은 ms에 찍히면 `ingest_log.py`가 "같은 시각에 내용이 다른 줄"로 멈춘다(코드 `ingest_log.py` `parse_log`). 일어날 가능성은 낮다(가정). 일어나면 그 줄 하나를 빼고 읽는다.
- **확인 필요의 결과.**
  - Spring이 `SmartLifecycle.stop`을 DataSource 닫기 전에 부르는가: **그렇다**(`StateBatchShutdownSpringTest`, Spring Boot 4.1.2, `postgres:17`). 저장 주기를 1시간으로 두고 메시지를 넣은 뒤 컨텍스트를 닫으면, 다음 컨텍스트에서 DB에 마지막 값(설비 STOP, 라인 1, AGV 1, 이력)이 있다. DataSource가 먼저 닫혔다면 종료 저장이 실패해 행이 없다.
  - Paho `disconnect`가 처리 중인 콜백을 기다리는가: **끝까지 기다리지 않는다**(`PahoCloseMosquittoTest`, Paho 1.2.5, `eclipse-mosquitto:2.0.22`, 3번 반복 같은 결과). 콜백 하나가 도는 중에 닫으면 닫기는 바로 돌아오고 콜백은 그 뒤에 끝까지 돈다(인터럽트되지 않음). Paho 안에서 기다리던 메시지가 있으면 그것을 콜백 스레드가 모두 "꺼낼" 때까지만 기다린다(메시지 3건, 콜백 1초: 닫기는 2.0초 뒤 돌아왔고 3번째 콜백은 그 뒤 1초 동안 돌았다).
    - 그래서 D38의 "구독 닫기" 뒤에도 메시지 1건이 처리 중일 수 있다. 그 콜백이 이미 `handleState` 안이면 마지막 저장의 꺼내기가 같은 잠금을 기다리므로 저장된다. 아직 들어가기 전이면 마지막 저장 뒤에 반영되어 **그 상태 메시지 1건은 저장되지 않는다**(재현하지 않음, 코드와 위 관찰로 추론). 상태는 다시 켠 뒤 1초 안에 다시 온다. 고치려면 Runner가 처리 중인 콜백 수를 세어 0이 될 때까지 기다리면 된다. 이번 PR에 넣지 않고 이슈 #30으로 미뤘다(2026-12-10 사용자 결정).
  - `@Transactional`은 시작할 때 커넥션을 잡는가(D33 가정): **그렇다. 단 풀이 DB가 꺼진 것을 안 뒤에 실패한다**(`StateBatchDbDownSpringTest`, 컨테이너를 끔, Hikari `connection-timeout` 500ms). 그때 `handle`(@Transactional)은 본문 전에 `CannotCreateTransactionException`(cause `SQLTransientConnectionException`)으로 실패하고 메모리가 바뀌지 않는다. 끈 직후에는 풀에 남은 커넥션을 받아 시작하고, SQL을 보내지 않으면 실패하지 않았다(처음 쓴 테스트가 이것 때문에 실패했다).
  - DB가 꺼져도 `batch`의 상태 처리와 끊김 판정은 계속되는가: **그렇다**(같은 테스트). 끈 뒤 상태 메시지가 메모리에 반영되고, 판정 시간이 지나면 설비·라인이 COMM_LOST가 된다. 저장기는 실패를 WARN으로 남기고 되돌린다(`flush_pending` ≥ 2).
  - DB가 꺼졌을 때 저장기가 받는 예외(#27의 전제): 끈 직후 1번 `TransactionSystemException: JDBC rollback failed`(실행에 따라 안 나오기도 함, 사슬은 확인하지 못함), 그 뒤 계속 `CannotCreateTransactionException` ← `SQLTransientConnectionException`(SQLState `08001`) ← `PSQLException`(`08001`) ← `ConnectException` 또는 `EOFException`. **둘 다 `IngestStats.classify`로는 OTHER다.** #27의 판정 목록에 `CannotCreateTransactionException`과 SQLState `08xxx`는 이미 있다. `TransactionSystemException`(롤백 실패)의 사슬에 `08xxx`가 있는지는 확인 필요다(없으면 "일시·연결 오류가 아닌 실패"로 세어 연속 수를 올린다). → 2-c-2 B 결과: `getCause()` 사슬에는 없고 `getApplicationException()` 쪽에 있다. 그쪽도 보게 고쳤다.
  - 재지 않은 것: DB가 응답 없이 멈춘 경우(연결은 되는데 답이 없음, 컨테이너 pause). 이때 저장 스레드는 드라이버가 돌아올 때까지 멈출 수 있다(가정). → 2026-12-11에 쟀다: 쓰는 도중에 멈추면 90초 내내 기다렸다(#32). 저장은 서비스 잠금 밖이라 상태 처리는 막지 않는다(2-c-1 테스트).
- 테스트: `TrackingRunnerStateFlushTest` 14개(가짜 저장소·구독자: 라우팅 3, 주기 저장 1, 종료 순서 4, 설정 오류 3, 요약 줄 3), `StateBatchShutdownSpringTest` 2개, `StateBatchDbDownSpringTest` 1개, `PahoCloseMosquittoTest` 2개, `test_ingest_log.py` 1개(새 키가 든 줄. 파서가 모르는 키를 무시하므로 처음부터 통과했다. 형식을 고정하는 테스트다).
- 먼저 실패 확인: 동작 없는 뼈대(생성자·메서드 시그니처)만 두고 돌려 새 Java 테스트 17개 중 14개 실패를 본 뒤 구현했다(그때의 Paho 테스트는 "기다린다"로 썼다가 관찰 결과에 맞춰 고쳤다).
- 일부러 틀리게 바꿔 본 검증 9개 모두 `TrackingRunnerStateFlushTest`가 잡았다: M1 batch 상태도 `handle`로, M2 batch 사건도 `handleState`로, M3 batch 판정을 `checkCommLost`로, M4 마지막 저장을 구독 닫기보다 먼저, M5 요약 줄을 마지막 저장보다 먼저, M6 판정 멈춤을 마지막 저장 뒤로, M7 마지막 저장 안 함, M8 저장 스레드를 켜지 않음, M9 `immediate` 종료에 요약 줄을 더함. 스크립트 `C:\study\ontrack-evidence\2026-12-10-state-flusher\mutate_2d.py`.
- 계획과 다르게 한 것: ① 테스트 클래스를 하나(`TrackingRunnerStateFlushTest`)가 아니라 넷으로 나눴다(가짜 / Spring 종료 / Spring DB 끔 / Paho). ② "설정 값이 틀리면 시작 실패"는 Spring 컨텍스트를 띄우지 않고 빈 메서드·생성자를 직접 불러 본다(빈 생성 예외 = 시작 실패). ③ ADR-0024는 이 PR에서 뺐다(리뷰 15분, 재측정 1 결과를 넣어 문서 PR로). ④ `ingest_log.py`가 `flush_*`를 뽑게 하는 일은 재측정 뒤로 미뤘다(사용자 지시).
- 백엔드 전체(`gradlew clean test`, Windows, Docker 켬): 1,324개, 실패 0, 건너뜀 45(2-c-2 A 때 1,305개 + 새 19개, 건너뜀 수는 같다). `tools/loadtest` 파이썬 테스트 137개 통과.
- 실제 앱을 `batch`로 띄워 보는 확인(×1에서 `flush_n`이 주기마다 약 +1, sampler로 상태 표가 1주기 안에 갱신)은 아직 하지 않았다. 재측정 1에서 한다.
- 하지 않은 것: 기본값을 `batch`로 바꾸기(재측정 1 뒤 한 줄 PR), 안전장치(#27), 사건 처리, 중복 판정.

**따로 낸 이슈 #20(이번에 고치지 않음, 사용자 지시 "사").** `agv_state.last_node_id`(varchar(40))처럼 칸 길이를 넘을 수 있는 문자열 칸이 있다. **검사기(`MessageValidator`)는 어떤 문자열 칸의 길이도 보지 않는다**(코드, `ee40f32`: 길이 검사 코드 없음). PR1(#3)은 `agv_state.order_id`를 varchar(64)로 늘렸고(V11), D6(64자 넘는 `orderId` 거부)은 구현하지 않았다(코드, `a2a4f80`에서 `MessageValidator`를 바꾸지 않음). 검사 단계에서 문자열 칸의 길이를 볼지 정한다. PR2 뒤에는 이런 행이 "따로 쓰는 키"로 빠져 매 주기 `flush_rows_dropped`가 는다(본 묶음은 막지 않음). D5와 같은 일이다.

**남는 위험.** 프로세스가 죽을 때 이력 손실 범위가 커진다(최대 1주기, DB 장애 중이면 그 동안). 행 수가 많으면 batch 한 번이 길어질 수 있다(측정 필요). 서버 여러 대는 서로 덮어쓴다(D32 한계). 설비 상태 행만 실패하고 그 이력 행이 커밋된 뒤 재시작하면, 같은 변화가 새 시각으로 한 번 더 기록될 수 있다(**재현하지 않음, 코드로만 확인**). 한 행 실패는 행마다 따로 판정하므로(예: `current_body_no` 길이 초과는 상태 행만 실패) 이력 S0→S1은 커밋되고 DB의 설비 상태는 S0로 남는다. 재시작 복구가 S0을 읽고, 장비가 다시 보낸 S1을 받으면 S0→S1을 새 변화로 보고 새 `at`(메시지 ts)으로 이력을 또 쌓는다. `UNIQUE(equip_id, at, to_state)`는 시각이 달라 막지 못한다(코드 `EquipmentTracker.java:42`, `V2__create_tracking.sql:109`)(2-c-2 결과).

### 재측정 1 (PR1 + PR4 + PR2 뒤)

4장 방법 그대로. 브로커 설정은 기준선과 같게 둔다(앱 변경 효과만 보려고). ×1·×10의 개선 전 값은 12-03 기준선이 아니라 눈금 맞추기 측정(`calib_main2`)이다(D29). 묻는 것: 처리량이 ×20 입력을 따라가는가, 상태 지연, 거짓 끊김, 사건 유실·중복, 브로커 dropped.

**두 방식을 같은 날 번갈아 잰다 (D39, 2026-12-09 사용자 승인).**
- 조건: 눈금 맞추기와 같다(같은 PC, 같은 컨테이너, 실행마다 새 DB, 같은 도구·절차·판정 기준, 눈금 맞추기 "측정 절차"). 바꾸는 것은 `TRACKING_STATE_WRITE_MODE` 하나다.
- 실행: 같은 날 A(`immediate`) → B(`batch`). 시간이 되면 B → A를 한 번 더 해서 순서 영향을 본다. 실행 하나 = ×1 300초 → 90초 → ×10 600초 → 90초 → ×20 600초.
- 실행 사이: backend 재시작, 새 DB, 브로커 껐다 켜기(앱 retained 0 확인), 밀림 해소 확인(4.3). A의 ×20은 기준선처럼 크게 밀릴 수 있으므로(기준선 ×20 약 215초, 측정) 해소까지 기다린 시간을 적는다.
- ×20의 개선 전 값은 같은 날 A 실행의 ×20이다(D29에서 정하지 않은 것을 정함).
- 측정 전: `ingest_log.py`가 `state_write_mode`, `flush_*`, `save_lat_*`도 뽑게 하는 작은 도구 PR을 2-d 뒤에 낸다.

**목표와 판정 (사용자 지시 "바").**
- 통과 기준 "p99 ≤ 1초, 최대 < 5초, 10분 동안 증가 없음"은 **처리 지연(`lat_*`, 처리 시작 시각 − ts)**에 대한 것이다. 지금과 같다.
- 저장까지의 지연(`save_lat_*`)은 판정에 넣지 않고 따로 보고한다. 기대 범위(계산, 실패 없을 때): 0초 초과, 주기 + 직전 저장 시간 + 이번 저장 시간 이하(PR2 "목표의 정의"). 넘으면 원인을 적는다.
- 함께 보는 값: `ok_state`/s, `flush_ms_sum`·`flush_ms_max`(저장 한 번이 주기보다 짧은가), DB 커밋/s(`batch`는 주기당 1~2 + 사건 + 측정 쿼리 3/s, 계산), 거짓 끊김 0, 사건 유실·중복 0, `broker_dropped_inc` 0, 실제 이력 행 수/초(`batch`의 `flush_rows_event` ÷ 요약 주기. 이력 큐 상한 근거인 계산값 약 3.9건/s와 비교, PR2 "저장 실패"). DB 방식 지연은 보조다(`batch`에서 2초 창 때문에 작은 쪽으로 치우친다, 4.2).

**측정 도구와 멈춤 조건이 보는 실패 항목 (사용자 지시 "마").** 지금 보는 `fail_*`, `rej_*`, `broker.dropped_inc`, 검산식에 더해 `flush_fail`, `flush_rows_dropped`, `flush_events_dropped`를 본다. 셋 중 하나라도 단계 구간에서 늘면 그 단계 결과를 해석하기 전에 원인부터 찾는다. `ingest_log.py`(도구 PR), 측정 절차 "같이 확인할 것", 4.3 밀림 해소 확인(`flush_pending`·`flush_pending_events`가 0 근처로 돌아옴)에 넣는다.

**사건용 MQTT 연결 분리(PR6)를 할지 판단하는 기준.** PR3에서는 하지 않는다. 재측정 1 결과로 정한다.
- 비교하는 값: 같은 단계, 같은 구간에서
  - 사건 지연 = 사건 표 `received_at − ts`(QoS 1 사건, 진짜 공장 몫, 기준선 "사건 지연" 표와 같은 방법)
  - 상태 지연 = PR4 앱 히스토그램(진짜 장비 몫)
- 두 값은 재는 방법이 다르다(DB 칸 vs 앱 히스토그램). 그래서 눈금 맞추기 측정에서 잰 "두 방식의 차이"를 오차 폭으로 쓴다.
- **PR6을 한다:** ×10 또는 ×20에서 사건 지연 p99 − 상태 지연 p99가 그 오차 폭보다 크다. 또는 브로커 dropped가 늘었는데 사건 유실이 1건 이상이다(사건이 상태와 같은 대기열에서 버려졌다는 뜻이므로).
- **PR6을 하지 않는다:** 위 둘 다 아니다. 결과와 판단을 재측정 1 문서에 적는다.
- 왜 분리가 효과가 있을 수 있는지: 브로커의 보낼 대기열은 연결마다 따로다(코드 `lib/packet_mosq.c:156-168`이 연결별 `out_packet_count`를 본다). 지금은 상태(QoS 0)와 사건이 한 연결이라 상태가 밀리면 사건도 같이 밀리고 버려진다(측정, 재현 A). 효과 크기는 모름.

### PR3. 사건: 커밋 뒤 응답

**순서.** DB 커밋 → 메모리 → 화면 알림 → 중복 기억 → PUBACK.

**Paho 수동 응답.** `client.setManualAcks(true)`를 연결 전에 부르고, 성공한 QoS 1 메시지만 `client.messageArrivedComplete(message.getId(), message.getQos())` (코드 `MqttClient.java:685,689`, `CommsCallback.java:433-444`). 구독자 인터페이스(`MessageSubscriber`)는 핸들러가 결과를 돌려주거나 "응답 함수"를 받도록 바꾼다. 지금은 `(topic, payload)`만 넘긴다(1.1).

**재시도와 최종 실패.** 브로커는 응답 못 받은 메시지를 **다시 연결할 때까지 다시 보내지 않는다** (측정, 재현 A; 코드 `src/database.c:831-856`, MQTT 3.1.1). 그래서 "응답 안 하고 기다리면 다시 온다"는 기대할 수 없다. 재시도는 OnTrack 안에서 한다.

- 1안(추천): **사건 전용 저장 스레드 1개 + 대기열.** 콜백 스레드는 사건을 대기열에 넣고 바로 돌아간다(상태 처리가 막히지 않음). 저장 스레드가 차례로: 메모리에서 "다음 상태" 계산(메모리는 안 바꿈) → DB 저장·커밋 → 메모리 반영 → 알림 → 중복 기억 → `messageArrivedComplete`.
  - 사건 메모리를 바꾸는 스레드가 이 하나뿐이라, 계산과 반영 사이에 다른 사건이 끼지 않는다. 상태 메시지와 같은 맵을 만지는 곳이 있는지 확인 필요(예: 경보가 둘 다 읽음).
  - 일시 오류: 같은 사건을 간격을 늘리며 계속 재시도(응답 안 함). 그동안 뒤 사건도 기다린다(순서 유지). 응답 안 한 QoS 1이 브로커 inflight 한도(기본 20, `conf.c:192-206`)를 채우면 브로커가 새 사건을 자기 대기열에 쌓는다 → 사건은 브로커에 남는다. 이때 QoS 0 상태가 계속 오는지 확인 필요(`src/database.c:38,65`).
  - **재시도 시간 경고:** 한 사건의 재시도가 정해진 시간(설정 `ontrack.tracking.event-retry-warn-after`, 값은 PR3 구현 전에 다시 보여 줌)을 넘으면 WARN 1번(msg_id, 토픽, 시도 횟수, 첫 실패 시각) + 카운터 "재시도 시간 초과" +1. 계속 실패하면 같은 시간마다 다시 WARN. 성공하면 INFO로 "회복, 걸린 시간". 요약 로그에 "응답 안 한 사건 수·가장 오래된 나이"를 같이 낸다.
  - 영구 오류(제약 위반 등): N번(D8 확정: 3에서 시작, 시험으로 조정) 뒤 격리하고 응답한다. 응답하지 않으면 inflight 한 칸을 영원히 차지한다.
  - 재시도 대상을 Spring 분류 그대로 정하면 DB 연결 실패가 빠진다(`CannotGetJdbcConnectionException`은 `NonTransientDataAccessException` 쪽, spring-tx 7.0.10 javap로 확인, #5). PR3에서 따로 정한다.

**격리한 사건 남기기.**
- 원본 메시지를 파일로 남긴다. 한 줄에 한 건(JSON Lines): 격리 시각, 토픽, msg_id(파싱 실패면 null), QoS, 원본 payload 문자열 그대로, 실패 종류(예외 클래스, SQLState), 시도 횟수.
- 위치: 설정 `ontrack.tracking.quarantine-dir`. 기본 경로는 PR3 구현 전에 다시 보여 준다. 저장소 안이면 커밋되지 않게 `.gitignore`를 확인한다.
- 날짜별 파일(`quarantine-YYYY-MM-DD.jsonl`, UTC). 덧붙여 쓰기만 한다. 파일 쓰기가 실패하면 ERROR 로그에 같은 내용을 남기고 응답은 그대로 한다(가정: 파일 실패로 브로커 inflight를 막지 않는 쪽이 낫다. 다른 정책이 필요하면 구현 전에 다시 묻는다).
- PR4 집계: 요약 로그에 "격리 건수(누적, 이번 주기)"를 넣는다. 누적이 0보다 크면 그 줄을 WARN으로 낸다.
- 다시 넣기(파일 → 처리) 도구는 이번 범위 밖이다. 사람이 파일을 보고 판단한다.

**사건을 별도 스레드로 옮길 때 처리 순서 (코드로 확인, c325678).**
지금은 상태와 사건이 같은 콜백 스레드에서 받은 순서대로 메모리에 들어간다(1.1). 옮기면 사건은 DB 저장이 끝난 뒤에 메모리에 들어가므로, 상태보다 늦게 보일 수 있다. 그 순서에 기대는 곳:

| 곳 | 읽는 것 | 순서가 바뀌면 | 확인 |
| --- | --- | --- | --- |
| tracker끼리 | 각 tracker는 자기 맵만 읽는다(Vehicle→차량, Task→task·배정, EquipReport→설비 이벤트·값, Equipment·Line·Agv→각자) | 영향 없음 | (코드 `VehicleTracker.java:37,106-114`, `TaskTracker.java:35-97`, `EquipReportTracker.java:49,53`, `EquipmentTracker.java:32,54,81,89`, `AgvTracker.java:59,80`, `LineTracker.java:35,54`의 `store.get*/all*`) |
| `TrackingService.apply` | 사건 분기는 상태 tracker를 읽지 않고, 상태 분기는 사건 tracker를 읽지 않는다 | 영향 없음 | (코드 `TrackingService.java:244-305`) |
| 경보: AGV 변화 알림 | 통신 끊긴 AGV면 `orderId`로 task를 찾는다 | task 사건이 아직 메모리에 없으면 task 없이 판정한다 | (코드 `AlertService.java:173-180`) |
| 경보: AGV 진행 없음(1초) | 모든 AGV의 `orderId`로 task를 찾는다. task가 없거나 task 상태가 바뀌면 후보를 지우고 다시 센다 | 사건이 늦으면 옛 task 상태로 세거나, task 없음으로 해제된다. 늦은 사건이 들어오는 순간 "상태 바뀜"으로 처음부터 다시 센다 | (코드 `AgvStallJudge.java:68-88`) |
| 경보: 라인 정지 여유(1초) | 차량 목록, task 목록 | 사건이 늦은 만큼 옛 차량·task로 계산한다 | (코드 `LineStopMarginCalculator.java:92,324`) |
| ETA 출처(1초) | task 목록 | 같음 | (코드 `BfPickupEtaSource.java:59`, `AgvPositionEtaSource.java:138`) |
| 화면 설비 응답 | 설비 상태 + 설비 이벤트 목록을 보낼 때 함께 읽음 | 이벤트가 늦게 붙어 나간다. 다음 알림 때 맞춰진다 | (코드 `RealtimeTrackingListener.java:51`, `TrackingQueryService.java:48`) |
| 사건끼리 | task와 배정, 키트 이벤트와 키트 공급 task | 한 스레드에서 받은 순서대로라 지금과 같다 | (PR3 1안 설계) |

- 정리: 메모리 값끼리 서로 기대는 곳은 **경보 판정**(AGV 진행 없음, AGV 끊김 메모, 라인 정지 여유, ETA)뿐이다. 이들은 AGV 상태(상태 길)와 task·차량(사건 길)을 함께 읽는다.
- 지금도 두 길은 같은 순간의 값이 아니다. 경보 판정은 `AlertService`의 잠금으로 돌고, 메시지 처리는 `TrackingService`의 잠금으로 돈다. 서로 다른 잠금이라 판정 도중에 메시지가 반영될 수 있다(코드 `AlertService.java:167-168,189-190`, `TrackingService.java:138-139`). 또 FMS와 AGV 시뮬레이터는 따로 발행하므로 도착 순서도 보장되지 않는다(계약 `interface.md:48-63` 발행자가 다름). 그래서 이 판정들은 이미 짧은 어긋남을 견뎌야 한다(가정, 테스트로 확인 안 함).
- 바뀌는 것은 어긋남의 **길이**다. 지금은 메시지 몇 건 처리 시간이다. 옮긴 뒤에는 사건 저장 시간이고, DB가 멈추면 끝없이 길어진다.
- 대책(PR3에 넣음): 응답 안 한 사건의 가장 오래된 나이가 재시도 경고 시간을 넘는 동안, 위 경보 판정 결과에 "사건 반영 밀림"을 로그로 남긴다. 판정을 멈추거나 "모름"으로 바꿀지는 경보 동작이 바뀌는 일이라 PR3 구현 전에 다시 묻는다(D14).
- 테스트: AGV state(orderId=T1)가 먼저 오고 task T1이 저장 지연 뒤 들어오는 경우, AGV 진행 없음 판정이 (a) task 없는 동안 경보를 열지 않고 (b) task가 들어온 뒤 처음부터 센다(지금 코드 동작을 고정하는 테스트).
  - 다른 스레드에서 `messageArrivedComplete`를 불러도 되는지 확인 필요(Paho 원본 `ClientComms.internalSend` 동기화 읽기 + 테스트).
- 2안: 콜백 스레드에서 바로 재시도(T3-116 2단계 안). 단순하다. 대신 재시도 동안 상태 처리도 멈춘다. 판정 시간(5초) 안에 끝나지 않으면 거짓 끊김이 생긴다.
- 결정 D8.

**중복 기억 위치.** 지금은 반영 전에 기록한다(1.2 순서 5). 바꾼 뒤: 반영 전에는 "본 적 있나"만 보고, 기록은 커밋 뒤에 한다. DB 쪽은 이미 msg_id UNIQUE + `ON CONFLICT DO NOTHING`이라 두 번 와도 1행이다(`V2:67`, `V5:56`, `V5:71`, `V6:32`). 저장 실패한 사건이 재연결로 다시 오면(dup=1) 이번에는 반영된다.

**알림 경고.** 알림이 커밋 뒤로 간다. 지금 키트 재고가 쓰는 `afterCommit` 방식과 같은 자리다(코드 `TrackingService.java:312-330`).

**경보(사람에게 알림).** 새 경보 종류는 `alert.type` CHECK 변경(마이그레이션)이 필요하다(`V3__create_alert.sql:26`, `V9:11-13`). A 단계에서는 ERROR 로그 + 카운터 + 요약 로그의 "응답 안 한 사건 수·가장 오래된 나이"로 한다. 화면 경보는 결정 D10.

**사건 구독 연결 분리는 PR3에 넣지 않는다.** 재측정 1의 판단 기준을 넘을 때만 별도 PR(PR6)로 한다(3장 "재측정 1").

**바꿀 파일(예상).** `PahoMessageSubscriber`, `MessageSubscriber`, `TrackingRunner`, `TrackingService`(사건 분기), 새 `EventWriter`(서비스), 새 격리 기록기(인터페이스 + 파일 구현, AGENTS §5 외부 연결), PR4 요약 로그, `VehicleTracker`·`TaskTracker`·`EquipReportTracker`(다음 상태 계산과 반영 나누기), 테스트용 가짜 구독자.

**테스트(먼저 실패).**
- 정상: 사건 1건 → DB 1행 → 메모리 → 알림 → 응답 1번(가짜 구독자가 기록). 순서도 단정.
- 두 번: 같은 msg_id → 두 번째는 DB 0행, 알림 0, 응답 1번 더(중복도 응답해야 inflight가 비워짐).
- 범위 밖·빈 값: 거부된 사건 → 저장·알림 없음, 응답함(다시 와도 거부되므로).
- 저장 실패(일시): DB 예외 2번 뒤 성공 → 응답은 성공 뒤 1번, 메모리·알림도 그 뒤. 그동안 상태 메시지는 처리됨.
- 저장 실패(영구): N번 실패 → 격리 ERROR(msg_id 포함), 카운터 +1, 응답 1번, 메모리 안 바뀜.
- 재연결 재전송: 저장 실패 후 같은 msg_id가 dup=1로 다시 옴 → 반영됨(중복으로 버리지 않음).
- 격리 파일: 영구 오류 1건 → 파일에 1줄, 원본 payload가 바이트 그대로(한글 포함) 들어 있음. 같은 사건이 두 번 격리되면 2줄(덧붙이기만). 빈 payload도 1줄. 파일 쓰기 실패(쓸 수 없는 폴더) → ERROR 로그에 같은 내용, 응답은 함.
- 격리 집계: 격리 1건 → 요약 로그 격리 누적 1, 그 줄이 WARN.
- 재시도 시간 경고: 가짜 시계로 경고 시간 직전 → WARN 없음, 넘김 → WARN 1번 + 카운터 1, 성공 → 회복 INFO.
- 순서: 위 "처리 순서" 표의 테스트.
- 실제 브로커 시험(Testcontainers Mosquitto 2.0.22 또는 로컬 `qd-mqtt`처럼): 응답 안 한 사건이 backend 재연결 뒤 다시 오는지. Testcontainers Mosquitto는 새 의존성이 아니다(`testcontainers` 일반 컨테이너, 확인 필요).

**끝난 기준.** 테스트 통과. DB를 30초 멈추는 수동 시험(T3-116 계획의 B 시나리오)에서 사건 0건 유실, 상태 화면은 계속 움직임.

**남는 위험.**
- 재시도가 길어지는 동안 사건은 브로커에 쌓인다. 응답 안 한 사건이 inflight 한도를 채우면 그 뒤 사건은 브로커 대기열로 간다. 그 대기열이 `max_queued_messages`에 닿으면 **브로커가 버린다**(코드 `lib/packet_mosq.c:156-168`, 측정 재현 A). 버린 사건은 다시 연결할 때까지 다시 오지 않는다. 즉 DB 장애가 길면 "커밋 뒤 응답"만으로는 유실을 막지 못한다. 재시도 시간 경고와 브로커 dropped 감시(PR4)가 이 상황을 알리는 장치다. 대기열 크기는 PR5에서 다룬다.
- 사건 대기열이 OnTrack 메모리에도 있다. 응답 전이라 브로커에도 남지만, 브로커 `persistence false`면 브로커가 꺼질 때 사라진다 → PR5.
- 사건 저장이 오래 밀리면 화면 사건 표시와 경보 판정(처리 순서 표)도 늦는다. 의도된 동작이고 ADR에 적는다.
- 격리 파일에 원본 payload가 그대로 남는다. 지금 메시지에는 비밀값이 없다(가정: 계약 `interface.md` 3장 필드에 비밀값 없음). 파일은 커밋하지 않는다.

### PR5. 브로커 설정 변경안

지금 설정은 `listener 1883`, `allow_anonymous true`, `log_dest stdout`, `max_queued_messages 50000`뿐이다(코드 `infra/mosquitto/mosquitto.conf`, c325678). 나머지는 기본값: inflight 20, 바이트 한도 없음, `persistence false`, `autosave_interval 1800`, `queue_qos0_messages false` (코드 `conf.c:156-157`, `:192-206`).

변경안(파일은 바꾸지 않음, 사람이 반영):

| 항목 | 변경안 | 근거 | 한계 |
| --- | --- | --- | --- |
| `persistence true` + `persistence_location /mosquitto/data/` | 켠다 | 브로커 재시작 때 지속 세션과 쌓인 QoS 1이 남는다. 지금은 사라진다(기본 false) | 저장 주기 사이에 브로커가 죽으면 그만큼 잃는다. compose에 볼륨 필요(`compose.yml`, 사람 반영) |
| `autosave_interval` | 1800초보다 짧게(값은 결정 D12) | 기본이면 최대 30분치를 잃는다(코드 `conf.c:156`) | 짧을수록 디스크 쓰기가 잦다. 비용은 측정 안 함 |
| `max_queued_messages` | 지금 50000 유지, 재측정 2에서 버림이 남으면 다시 정함 | 이 값에 닿으면 버린다(코드 `lib/packet_mosq.c:156-168`) | 올리면 브로커 메모리가 는다. 원인(느린 수신)은 못 고친다 |
| `max_queued_bytes` | 넣지 않음(추천) | 넣으면 메모리는 막지만 더 일찍 버린다 | - |
| `max_inflight_messages` | 기본 20 유지 | PR3 1안에서 응답 안 한 사건이 여기서 멈춰 브로커에 쌓인다. 이것이 원하는 동작 | 올리면 OnTrack 쪽 대기가 늘 뿐 |

**설정만으로는 못 막는 것.** 수신자가 계속 느리면 어떤 한도든 결국 찬다. 그래서 PR2(처리량)와 PR3(커밋 뒤 응답), 필요하면 PR6(사건 연결 분리)이 본 대책이고 PR5는 보조다.

**테스트.** 설정 파일은 단위 테스트가 없다. 확인: 브로커 재시작 전 QoS 1 사건 N건을 응답 안 한 채 두고 → 브로커 재시작 → backend 재연결 → N건 도착(수동 시험, 로그 남김).

**끝난 기준.** 사람이 반영. 위 수동 시험 통과. 재측정 2에 설정 차이를 표로 적음.

**남는 위험.** 디스크 쓰기 비용, 볼륨 관리. 시연 PC마다 볼륨 위치가 다를 수 있다.

### 재측정 2 (PR3 + PR5 뒤)

4장 방법 + backend 재시작 절차(4.4). 묻는 것: 사건 유실 0, 중복 0, 버림이 생겨도 재연결 때 다시 오는가.

---

## 4. 재측정 방법

### 4.1 기준선과 같게 둘 것

- 발생기: `tools/loadtest/loadgen.py --scale N --duration 600 --workers 4 --port 1884`. 단계 ×1 → ×10 → ×20, 각 600초, 사이 90초 멈춤(`loadtest-baseline.md` §5).
- 진짜 공장 ×1: backend, FMS, AGV 시뮬레이터, 생산 시뮬레이터. 계획 발행은 사용자가 화면에서 직접.
- 측정기: `sampler.py`, `recorder.py`, `measure_proc.ps1`, `jstat`, `loadtest_count.py watch/count`, `analyze.py`.
- 브로커: `eclipse-mosquitto:2.0.22`. 재측정 1은 기준선과 같은 설정. 재측정 2는 PR5 설정, 차이를 표로 적는다.
- 같은 PC, 같은 DB 이미지(`postgres:17`). 다르면 적는다.

### 4.2 저장 방식이 바뀌어도 비교할 수 있는 지표

| 지표 | 기준선 방법 | 재측정 방법 | 비교 가능? |
| --- | --- | --- | --- |
| 처리량 | sampler가 본 상태 갱신 수/초 | PR4 카운터 "반영"/초(주) + sampler(보조) | 카운터는 PR4를 기준선 코드에서 먼저 돌려 맞춰 본다(결정 D3) |
| 상태 지연 | DB `last_received_at − last_ts` (sampler, 최근 2초 행) | PR4 히스토그램: 처리 시작 시각 − ts (같은 정의) | 정의가 같다. 2초 창 문제(아래) 때문에 DB 방법은 보조 |
| DB 반영 지연(새) | 없음 | 일괄 커밋 시각 − 수신 시각 | 새 지표. 장애 때 잃는 폭을 보여 준다 |
| 사건 지연 | DB `received_at − ts` | 같음 | 사건 저장 방식만 바뀌고 칸 의미는 같다. PR3 뒤에는 `received_at`이 대기열 넣는 시각인지 저장 시각인지 정해 적는다 |
| 사건 유실·중복 | `loadtest_count.py count` | 같음 | 같음 |
| 거짓 끊김 | `loadtest_count.py watch`(DB를 1초마다 읽음) | 같음 + PR4 카운터(메모리 판정 수) | DB는 최대 1주기 늦게 보인다. 횟수는 같고 시각만 늦음(가정) |
| 브로커 버림 | `$SYS/.../dropped` (recorder) | 같음 + PR4 WARN | 같음 |
| DB 커밋/초 | `xact_commit` 증가량 | 같음 | 줄어드는 것이 의도. 판정 기준에는 넣지 않는다 |

- 2초 창 문제: sampler는 `last_received_at > now() − 2초`인 행만 본다(코드 `sampler.py:29-33`). PR2 뒤에는 행이 최대 1주기 늦게 써지므로, 지연이 큰 행일수록 창 밖으로 빠진다. 그래서 DB 방법은 작은 쪽으로 치우친다(가정). 주 지표를 앱 안 히스토그램으로 바꾼다.
- 화면 끝까지의 지연(WebSocket 수신 시각)은 이번에 재지 않는다. 로그인이 필요해 측정 클라이언트를 만들 수 없다(로그인 자동화를 하지 않음). 필요하면 사용자가 로그인한 화면에서 따로 정한다.

### 4.3 단계 사이 밀림이 풀렸는지 확인

다음 단계를 시작하기 전에(그리고 마지막에 셀 때) 아래가 모두 맞아야 한다.
1. 발생기 멈춤.
2. PR4 요약 로그: "받음"이 2주기 연속 거의 늘지 않음(진짜 공장 몫만), 사건 대기열 0, 응답 안 한 사건 0.
3. `$SYS/broker/store/messages/count`가 단계 전 값 근처로 돌아옴(측정, 재현 A에서 쓴 값).
4. 진짜 설비 상태 지연이 평소(기준선에서 최대 0.05초, 측정)로 돌아옴.
안 풀리면 90초를 넘겨 기다리고, 기다린 시간을 적는다. 기준선도 마지막에 이렇게 확인했다(`loadtest-baseline.md` §5, 01:47:53).

### 4.4 재측정 2의 backend 재시작 절차

목적: 브로커가 버렸지만 inflight로 남긴 사건이 재연결 때 다시 와서 저장되는지.

1. ×20 단계를 돌린다. `$SYS` dropped가 늘었는지 본다. 늘지 않았으면 버림 조건이 안 생긴 것이므로, 재현 A 방식(느린 수신, `ontrack-evidence/2026-12-04-qos1-drop/`)으로 따로 만든다.
2. 밀림이 풀린 뒤(4.3) `loadtest_count.py count`로 유실 목록(msg_id)을 저장한다.
3. backend를 정상 종료한다(같은 client id 유지, `ONTRACK_SERVER_NO` 그대로). 정상 종료에서 마지막 상태 저장 로그를 확인한다.
4. backend를 다시 켠다. 복구 로그와 연결 로그(`MQTT 연결 ... reconnect=`)를 남긴다.
5. recorder와 앱 로그에서 dup=1로 다시 온 msg_id를 모은다.
6. 다시 센다. 2의 유실 목록 중 몇 건이 DB에 생겼는지, 새 중복은 0인지.
7. 같은 절차를 강제 종료(kill)로 한 번 더 한다. 잃은 상태 행 범위를 4.2 "DB 반영 지연"과 비교한다.
- 한계: 브로커를 다시 켜면 inflight가 사라진다(PR5 전). 이 절차는 브로커를 켜 둔 채로 한다.

### 4.5 결과물

`docs/measure/loadtest-after-a.md`(가칭)에 기준선 표와 같은 열 + "개선 후" 열. 측정 방법과 명령을 같이 적는다(AGENTS §11 숫자 규칙).

---

## 5. 하지 않는 것

- Redis Streams(B 단계), Redis 상태 저장소 구현.
- Kafka(ADR-0022 목표 구조).
- 화면(UI) 변경. 화면 API 응답 모양도 바꾸지 않는다.
- 서버 여러 대(D-049).
- 복구 SQL 개선(T3-XXX §9의 "3 재시작 복구 SQL"은 별도).
- 모든 문자열 칸의 길이 검사 정리(검사기는 어떤 문자열 칸의 길이도 보지 않는다. D6 미구현, 12-09 확인).

---

## 6. 결정 (2026-12-04 사용자)

- **확정:** D0, D3, D8, D9. V11은 이 계획이 쓴다.
- **추천안대로 가되, PR마다 구현 전에 해당 결정을 다시 보여 준다:** 나머지 전부. "다시 보일 때" 칸이 그 PR이다.

| # | 정할 것 | 상태 | 추천(=지금 따르는 안) | 이유 | 다시 보일 때 |
| --- | --- | --- | --- | --- | --- |
| D0 | 기존 계획 T3-116, T3-117과의 관계 | 확정 | 이 계획이 둘을 대신한다. 두 브랜치는 머지하지 않고 테스트 아이디어만 가져온다 | 범위가 겹친다(T3-117 ≈ PR2, T3-116 2단계 ≈ PR3) | - |
| D1 | "바뀜" 비교 칸 | 확정(12-09) | 1안 전부(시각 포함). 반영·끊김 판정 때마다 그 키를 표시 | 기존 측정 도구·DB 의미 유지. 행 수 증가는 재측정으로 본다 | - |
| D2 | 저장 주기 | 확정(12-09) | 1초, 설정으로(`state-flush-interval`), 고정 지연 | 상태 재전송 주기와 같다 | - |
| D3 | PR 순서 | 확정 | PR1 → PR4 → 눈금 맞추기 → PR2 → 재측정1 → PR3 → (조건부 PR6) → PR5 → 재측정2 | 같은 지표를 개선 전에도 찍고 두 방식 차이를 남긴다 | - |
| D4 | 관측 의존성 | 확정(12-07) | 없이(요약 로그) | 승인 대상 변경이 없고 재측정에 충분(가정) | - |
| D5 | `last_node_id`도 늘릴지 | 추천 | 노드 id 최대 길이를 재고 정함 | 지금 길이를 모름 | PR1 |
| D6 | 64자 넘는 orderId | 추천, **미구현** | 검사기에서 거부 | 일괄 저장 한 묶음을 깨지 않게. PR1(#3)은 칸만 64자로 늘렸고 검사기는 바꾸지 않았다(12-09 확인) | PR1 → #20 |
| D7 | 이력 큐 상한 | 확정(12-09) | 10,000행, 설정으로(`state-flush-event-queue-max`). 넘으면 오래된 것부터 버리고 `flush_events_dropped` | ×20 상태 변화 약 3.9건/s(계산: 발생기 설정값 + 리허설 run2 측정 비율, PR2 "저장 실패")면 약 43분(계산, ×20 실행에서 잰 값 아님, 진짜 공장 몫은 가정. 10,000 ÷ 3.9 ≈ 2,560초)의 DB 장애를 견딘다. 실제 ×20 이력 행 수는 재측정 1에서 잰다. 처음 판의 4.8건/s는 계산 오류(바로잡음) | - |
| D8 | 사건 재시도 방식 / 영구 오류 N | 확정 | 1안(사건 전용 스레드), N은 3에서 시작해 시험으로 조정 | 상태 처리를 막지 않는다 | - |
| D9 | V11 번호 | 확정 | 이 계획이 V11을 쓴다 | 이미 반영된 파일은 고치지 않는 규칙(AGENTS §6) | - |
| D10 | 사건 격리를 화면 경보로도 | 추천 | A 단계는 격리 파일 + 로그 + 카운터(0보다 크면 WARN) | 경보 종류 추가는 마이그레이션 필요 | PR3 |
| D11 | 사건 구독 연결 분리 | 사용자 지시 | PR3에서 뺀다. 재측정 1 판단 기준을 넘으면 PR6 | 효과를 측정으로 먼저 본다 | 재측정 1 결과 |
| D12 | `autosave_interval` 값 | 추천 | 재측정 2 전에 후보 2개로 짧게 재 보고 정함 | 디스크 비용을 모름 | PR5 |
| D13 | 파일 위치 | 사용자 지시 | 개인 저장소 `main`에서 `docs/<번호>-설명` 브랜치, `docs/plan/<번호>-ingest-reliability.md` | GitHub 이슈 규칙(머리말) | - |
| D14 | 사건 반영이 밀릴 때 경보 판정 | 추천 | 로그만 남기고 판정 동작은 지금대로 | 경보 동작을 바꾸는 일이라 따로 정한다 | PR3 |
| D15 | 재시도 경고 시간, 격리 폴더 기본 경로 | 추천 | 구현 전에 값을 보여 줌 | 값을 지어내지 않음 | PR3 |
| D16 | 눈금 맞추기 단계 길이 | 확정(12-08) | ×1 300초, ×10 600초 | 기준선 ×10 지연은 3~4.5분 뒤에 커지기 시작했다(측정). 300초면 큰 지연 구간과 처리 한계를 못 잰다 | - |
| D17 | PR4 나누기 | 확정(12-07) | PR 3개 4-a(카운터·요약 로그·식별자) → 4-b(지연 히스토그램) → 4-c(브로커 dropped), 이슈도 3개 | 리뷰 15분 크기. PR 하나 = 이슈 하나 | - |
| D18 | 요약 로그 주기 | 확정(12-07) | 기본 10초, 설정으로 바꿈 | `$SYS` 주기(기본 10초)와 같다. 300초 단계면 30개 구간(계산) | - |
| D19 | 카운터·구간을 비우는지 | 확정(12-07) | 비우지 않는다(누적). 요약 스레드가 앞 스냅숏과의 차이로 주기 값을 계산. 요약 로그에 누적 값 필수, 주기 백분위는 덧붙임 | 주기 경계에서 수가 섞이거나 잃지 않게. 스크립트가 아무 구간이나 다시 계산할 수 있게 | - |
| D20 | 지연 히스토그램 범위 | 확정(12-07) | 설비 status, 라인 status, AGV state 중 반영된 것 | DB 방식(상태 표 3개)과 같은 범위 | - |
| D21 | 진짜/복제 구분 | 확정(12-07) | 제품 코드에 넣지 않는다. 눈금 맞추기에서 DB 방식을 앱과 같은 모집단(전체 장비)으로도 계산 | 시험 도구 규칙을 제품 코드에 넣지 않음 | - |
| D22 | 음수 지연 | 확정(12-07) | `lat_neg`로 따로 세고 가장 낮은 구간에도 넣는다 | 0~5초 미래 ts는 받아들인다(`TrackingService.java:145`) | - |
| D23 | `$SYS` 감시 연결 | 확정(12-07) | 별도 연결, 별도 client id. 값은 브로커 전체 누적, 줄면 초기화로 본다(주석·문서에 적음) | 처리 연결이 밀릴 때 같이 밀리지 않게(가정) | - |
| D24 | 히스토그램 구간 경계 값 | 확정(12-07) | 1–1.5–2–3–5–7 반복, 0.01~700초 경계 30개 + 넘침 칸. `(아래, 위]` | 기준선 0.070~215.8초를 덮고 1초·5초가 경계라 그 판정은 칸 폭과 무관. 칸별 오차 최대 67%(계산). 더 촘촘한 안(경계 약 46개)은 로그가 길고, 1-2-5 안은 ×1 값을 구분 못 함 | PR4-b |
| D25 | 다시 연결한 뒤 dropped 첫 값 | 확정(12-08) | 앱 시작 뒤 처음 받은 값만 시작점. 다시 연결한 뒤 값은 직전 값과 비교, 줄면 초기화. 한계(재시작 뒤 값이 더 크면 잘못 더함)는 문서에 적음. uptime으로 재시작 구분은 나중 과제 | 끊긴 동안 생긴 버림도 센다 | PR4-c |
| D26 | 41자 주문 ID가 측정 중 안 나올 때 | 확정(12-08) | 모든 단계·기록이 끝난 뒤 맨 마지막에 한 건을 넣어 확인. 측정 구간에 섞지 않음. FMS 반응도 로그로 봄 | PR1 끝난 기준을 "조건 미발생"으로 남기지 않으려고 | - |
| D27 | 눈금 맞추기 PR 나누기 | 확정(12-08) | A(`ingest_log.py`, #11) → B(`analyze.py` a·b, 비교표, 판정 기준·절차) → C(결과 문서). 단계 실행 스크립트는 저장소 밖, 쓴 것을 결과 폴더에 저장 | 리뷰 15분 크기. B는 A의 파서를 쓴다 | - |
| D28 | 눈금 맞추기 도구 형식 | 확정(12-08) | `analyze.py --all-devices`(거르지 않음), `--ingest <ingest_log 결과>`로 구간과 경계를 함께 받음(`--from/--to`와 같이 못 씀), 비교표 `compare_latency.py`. 칸 넣기는 나노초 정수 비교(경계는 Decimal, Java `bucketOf`와 같음). `--ingest` 구간은 (시작, 끝], 기존 경로는 [from, to) 그대로 | 구간과 경계를 한 파일에서 받아 어긋남을 막는다. 소수 비교로 경계 값이 다른 칸에 들어가는 일을 막는다. 앱 요약 줄 두 개 사이와 같은 쪽으로 센다 | - |
| D29 | 재측정의 비교 기준 | 확정(12-09) | PR2 뒤 재측정의 ×1·×10 개선 전 값은 12-03 기준선이 아니라 눈금 맞추기 측정(`calib_main2`, `docs/measure/loadtest-calibration.md`)을 쓴다. ×20 비교 기준은 정하지 않음(확인 필요) | 개선 전 코드(PR2 전)에서 앱·DB 두 방식을 함께 잰 측정이다. 기준선과 조건이 여러 개 다르다(결과 문서 3.1절). ×10 처리량·지연도 기준선과 달랐고, 원인은 확인 필요다(결과 문서 7절, #17). 기준선과 비교하면 이 차이가 개선 전후 차이에 섞인다 | 재측정 1 |
| D30 | 설비 상태 변화 이력(`equipment_event`) 저장 | 확정(12-09) | 상태 행과 같은 묶음·같은 트랜잭션. 큐에 쌓고 합치지 않는다. 프로세스가 죽을 때 최대 1주기 손실 허용 | QoS 0 상태에서 만든 이력이다. 쓰는 길을 하나로 두는 쪽이 더 중요하다(사용자) | - |
| D31 | 바뀜 표시 방식 | 확정(12-09) | 키 + 처음 표시 시각만. 값은 꺼낼 때 메모리에서 읽음. 꺼내기는 서비스 잠금 안, 순서는 이력 꺼내기 → 표시 지우기 → 메모리 읽기. 표시는 표마다 `ConcurrentHashMap`, 이력은 `ConcurrentLinkedDeque`(실패 시 앞으로 되돌림) + 작은 잠금(`eventLock`)(2-b). 처음 판의 "레코드 맵 swap + merge"를 대체 | 옛 값을 들고 있는 곳이 없어 실패 뒤 다시 넣어도 옛 값이 끼지 않는다 | - |
| D32 | UPSERT 조건 | 확정(12-09) | 넣지 않는다(처음 판의 `WHERE last_received_at <=` 대체). 여러 대면 서로 덮어씀 → 한 대 전제, ADR에 한계 | 행을 쓰는 길이 하나(확인 표). 끊김 레코드는 `last_received_at`이 그대로라 시각으로 새 것을 못 가름. 서버 시계가 뒤로 가면 정상 값을 막음 | - |
| D33 | 트랜잭션 경계 | 확정(12-09) | `batch`: 상태는 `handleState`, 끊김은 `markCommLost`(트랜잭션 없음). `handle`·`checkCommLost`(@Transactional)는 그대로. `handle`의 동작은 그대로이고 본문을 `process()`로 옮겼다(2-b) | 트랜잭션은 시작 때 커넥션을 잡는다(가정, 2-d 확인). DB가 멈춰도 상태 처리가 돌게 | - |
| D34 | 묶음 저장 트랜잭션 | 확정(12-09) | `TransactionTemplate` + 행별 savepoint(`PROPAGATION_NESTED`). AGENTS §5의 예외 | 같은 클래스 안 호출은 @Transactional 프록시를 거치지 않는다 | - |
| D35 | 저장 실패 정책 | 확정(12-09) | 전체 실패: 표시 되돌림, 다음 주기 다시(횟수 제한 없음). WARN 첫 번째와 그 뒤 30번마다(`state-flush-warn-every`). 한 행 실패: 행별 savepoint로 범인만 빼고, 그 키는 "따로 쓰는 키"로 다음 주기부터 본 묶음 밖에서 따로 쓰고 성공하면 되돌림 | 30번 = 주기 1초면 30초마다 1줄(계산). 한 키 때문에 매 주기 전체가 느려지지 않게(사용자 지시 "나") | - |
| D36 | 저장 방식 설정 | 확정(12-09) | `state-write-mode` = `immediate`(기본) \| `batch`. 재측정 1 통과 뒤 한 줄 PR로 `batch` | 같은 날 번갈아 잼, 기존 동작·테스트 유지, 바로 되돌림 | - |
| D37 | 요약 로그 새 키, `save_lat` 정의 | 확정(12-09) | 줄 끝에 `state_write_mode`, `flush_*`, `save_lat_*`(PR2 "관측"). `save_lat` = 커밋 시각 − 처음 표시 시각. `batch`에서 `ok_state`는 "메모리 반영까지" | 키는 더하기만(형식 약속). 끊김 행은 `last_received_at`이 옛 값 | - |
| D38 | 종료 순서 | 확정(12-09) | 구독 닫기 → 판정 타이머 멈춤 → 저장 스레드 멈춤 → 마지막 저장(동기) → 마지막 요약 줄 → 요약 타이머 멈춤 → (Spring) DataSource 닫기 | 처리 중인 메시지까지 저장하고 연결을 닫는다 | - |
| D39 | 재측정 1 방식 | 확정(12-09) | 같은 날 `immediate`·`batch`를 번갈아 ×1·×10·×20. ×20 개선 전 값은 같은 날 `immediate` 실행 | D29에서 정하지 않은 ×20 기준을 같은 조건으로 잰다 | 재측정 1 |


---

## 부록 A. ADR 초안 (재측정 1 뒤 문서 PR에서 `docs/adr/0024-state-batch-save.md`로)

# ADR-0024: 상태 저장: 건별 커밋 vs 주기 일괄 커밋

- 날짜: (PR 날짜)
- 상태: 제안
- 결정한 사람: 팀 (초안 AI 정리, 팀 검토 필요)

## 배경
상태 메시지(설비·라인·AGV 현재값)도 1건마다 트랜잭션 1개로 저장했다(D-041). ×10·×20에서 처리량이 약 270~300건/s에 멈췄고, 처리 스레드 네이티브 샘플의 84%가 커밋이었다(측정, `loadtest-baseline.md`). 처리가 밀리자 브로커가 사건까지 버렸다(측정, `loadtest-missing-events.md`).

## 선택지
1. 지금처럼 건별 커밋.
2. 상태는 메모리가 원본, 바뀐 장비만 모아 주기마다 한 번에 커밋. 사건은 건별 커밋 유지.
3. 모든 메시지를 일괄 커밋.

## 결정
2. 상태 표는 화면이 읽지 않고(메모리를 읽음) 재시작 복구에만 쓰인다. 상태 토픽은 retained + 1초 재전송이라 잃어도 곧 다시 온다. 사건은 다시 오지 않으므로 DB를 원본으로 두고 건별로 저장한다.
- 설정 `ontrack.tracking.state-write-mode`로 `immediate`(건별, 기본) / `batch`(주기 일괄)를 고른다. 재측정으로 확인한 뒤 기본값을 바꾼다.
- 상태 변화 이력(`equipment_event`)은 상태 행과 같은 트랜잭션에 넣는다. `batch` 모드에서 상태 표를 쓰는 길은 저장 스레드 하나다.
- UPSERT에 시각 조건을 넣지 않는다. 쓰는 길이 하나이고, 통신 끊김 레코드는 마지막 수신 시각이 그대로라 시각으로 새 것을 가를 수 없다.

## 결과
좋아지는 점: 상태 처리에서 커밋이 빠진다. DB가 느려도 상태 화면과 통신 끊김 판정은 계속된다(가정, 측정으로 확인).
감수하는 점: 서버가 죽으면 마지막 저장 뒤의 상태와 상태 이력(`equipment_event`)을 잃는다(최대 1주기, DB 장애 중이면 그 동안). 재시작 복구 값이 최대 1주기 옛 값이다. DB의 `last_received_at`으로 지연을 재던 도구를 바꿔야 한다. D-041을 상태 표에 대해 대체한다.
한계: 설비 상태 행만 실패하고 그 이력 행이 커밋된 뒤 재시작하면, 같은 변화가 새 시각으로 한 번 더 기록될 수 있다(**재현하지 않음, 코드로만 확인**). 한 행 실패는 행마다 따로 판정해 그 행만 버리므로(예: `current_body_no` 길이 초과는 상태 행만 실패) 이력 S0→S1은 커밋되고 DB의 설비 상태는 S0로 남는다. 재시작 복구가 S0을 읽고, 장비가 다시 보낸 S1을 받으면 S0→S1을 새 변화로 보고 새 `at`(메시지 ts)으로 이력을 또 쌓는다. `UNIQUE(equip_id, at, to_state)`는 시각이 달라 막지 못한다(코드 `EquipmentTracker.java:42`, `V2__create_tracking.sql:109`). UPSERT에 조건이 없으므로 OnTrack을 여러 대 띄우면 서로 덮어쓴다. 지금은 한 대만 띄운다는 전제다(여러 대는 B 단계, D-049). `batch` 모드에서 요약 로그 `ok_state`는 커밋이 아니라 메모리 반영까지를 뜻한다(`state_write_mode` 키로 구분).
