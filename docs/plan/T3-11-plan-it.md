# T3-11 투입 계획 통합 시험 (17:30) — 입력, 기대 결과, 절차, 사전 실행 결과

- 범위: 업로드 → 목록 → 발행(`ontrack/v1/plan/released`, retained, QoS 1) → FMS·생산 시뮬레이터 수신.
- 제외: `BODY_REGISTERED` 발행, 진행률.
- 근거: `docs/design/interface.md` §3.6·§4~§6, `docs/api/plans.md`, `docs/design/plan-store.md`, `docs/design/plan-release.md`.
- 소비자 코드: FMS `origin/feat/T3-10-fms`(`fms/.../PlanParser.java`, `TaskBoard.applyPlan`). 생산 시뮬레이터(T3-18)는 계획 문서만 있고 코드가 없다.
- 이 파일은 PR이 머지되면 지운다(AGENTS.md §13). 시험 입력은 `docs/design/fixtures/plan/`에 남긴다.

## 1. 시험 입력

| 파일 | 내용 |
| --- | --- |
| `docs/design/fixtures/plan/plan-it-ok.csv` | 정상. `plan_id` = `PLAN-IT-261116-1730`, 3행. 파일 순서는 seq 2, 1, 3(정렬 확인용) |
| `docs/design/fixtures/plan/plan-it-invalid.csv` | 실패. `plan_id` = `PLAN-IT-261116-BAD`, 데이터 7행 중 6행이 틀림 |
| `docs/design/fixtures/plan/plan-released-it.example.json` | 사전 실행에서 브로커가 실제로 받은 메시지 |

- 인코딩은 UTF-8, BOM 없음, 줄 끝 LF.
- 정상 CSV의 SHA-256 = `a3f4824e706e3d28e022f93f4106f41ff0ea9bededce8074d16a93d504170538`. 이 PC에서 확인한 값이다.
- git이 줄 끝을 CRLF로 바꾸는 PC에서는 해시와 `msg_id`가 달라진다. 그래도 판정에는 문제가 없다(2.2).

**정상 CSV 행**

| 행 | seq | spec | qty | planned_start | priority | 확인하는 것 |
| --- | --- | --- | --- | --- | --- | --- |
| 2 | 2 | CHASSIS | 1 | (빈 값) | 긴급 | null 시각, 우선순위 1, 셀 없는 사양 |
| 3 | 1 | CARGO | 2 | 17:40:00 | 보통 | 시각 있음, 우선순위 0, 여러 대 |
| 4 | 3 | PASSENGER | 1 | 17:50:00 | 보통 | |

- 사양은 기준정보 `specs.json`의 `spec_code`(`CARGO`, `PASSENGER`, `WAV`, `CHASSIS`) 중에서 골랐다.
- 행 수 3, qty 합계 4.

**실패 CSV — 기대 오류.** 판정은 `row`·`field` 쌍으로 한다. `reason` 문구는 검증기 테스트(`PlanCsvValidatorTest`) 기준의 참고값이다.

| row | field | reason (참고) | 넣은 값 |
| --- | --- | --- | --- |
| 3 | `spec` | 사양 시트에 없는 사양입니다 (TRUCK) | `TRUCK` |
| 4 | `seq` | 순번이 3행과 겹칩니다 (2) | seq 2 두 번째 |
| 5 | `qty` | 1 이상 정수 | `0` |
| 6 | `planned_start` | `HH:mm:ss` 형식 | `9:40` |
| 7 | `planned_start` | `HH:mm:ss` 형식 | `24:00:00` |
| 7 | `priority` | 보통·긴급만 | `높음` |
| 8 | `priority` | 보통·긴급만 | (빈 값) |

- 2행은 정상이므로 오류가 없어야 한다.
- 오류는 7건, 틀린 행은 6개다. `message`는 "투입 계획에 틀린 행이 6개 있습니다"를 기대한다.
- 순서는 행 오름차순, 같은 행이면 열 순서다.

## 2. 기대 결과

### 2.1 HTTP (OPERATOR로 로그인)

| 순서 | 요청 | 기대 상태 | 기대 본문 | 근거 |
| --- | --- | --- | --- | --- |
| 1 | `POST /api/plans` 정상 CSV | `201` | `plan_id`=`PLAN-IT-261116-1730`, `version` 1, `status` `VALIDATED`, `row_count` 3, `total` 4, `duplicate` false | 제안 |
| 2 | 같은 파일 다시 | `200` | 1과 같고 `duplicate` true, `created_at`이 1과 같음 | 제안 |
| 3 | `POST /api/plans` 실패 CSV | `400` | `code` `PLAN_INVALID`, `errors` 7건(1장 표) | 계약 §4·§6 |
| 4 | `GET /api/plans` | `200` | `PLAN-IT-261116-1730`이 정확히 1건, `PLAN-IT-261116-BAD`는 없음. 바깥 `total` = 계획 건수 | 계약 §4 |
| 5 | `POST /api/plans/PLAN-IT-261116-1730/releases` | `200` | `status` `RELEASED`, `released_at` 있음 | 제안 |
| 6 | 같은 발행 다시 | `409` | `code` `CONFLICT`. MQTT 메시지가 새로 나가지 않음 | PM·계약 §6 |
| 7 | `GET /api/plans` | `200` | 같은 계획 1건, `status` `RELEASED` | |
| 8 | 없는 계획 발행 | `404` | `code` `NOT_FOUND` | 계약 §6 |

- 시험 DB에 다른 계획이 있으면 4·7은 "이 `plan_id`가 1건"만 본다.
- 같은 DB에서 다시 시험하면 1이 `200` + `duplicate: true`, 5가 `409`가 된다. 새 DB를 쓰거나 `plan_id`를 바꾼다.

### 2.2 MQTT `ontrack/v1/plan/released`

정상 CSV를 KST 2026-11-16에 올렸을 때의 기대 메시지다. `<…>`는 실행마다 다르다.

```json
{"msg_id":"<UUID>","ts":"<발행 시각>","plan_id":"PLAN-IT-261116-1730","version":1,"items":[
 {"seq":1,"spec":"CARGO","qty":2,"planned_start":"2026-11-16T17:40:00+09:00","priority":0},
 {"seq":2,"spec":"CHASSIS","qty":1,"planned_start":null,"priority":1},
 {"seq":3,"spec":"PASSENGER","qty":1,"planned_start":"2026-11-16T17:50:00+09:00","priority":0}]}
```

판정 규칙:

| 필드 | 규칙 |
| --- | --- |
| 토픽·옵션 | `ontrack/v1/plan/released`, retained, QoS 1. 새 세션 구독자가 QoS 1로 구독하면 `retained=1 qos=1`로 받아야 한다 |
| `msg_id` | UUID 형식(8-4-4-4-12 소문자 16진수). 값은 고정하지 않는다(파일 바이트로 정해진다). 같은 계획을 재시도해도 같은 값이어야 한다. retained로 다시 받은 값 = 처음 받은 값 |
| `ts` | `YYYY-MM-DDTHH:mm:ss.SSS+09:00`. 발행 응답의 `released_at`과 같은 시각 |
| `plan_id`, `version` | `PLAN-IT-261116-1730`, `1` |
| `items` | 정확히 3개, `seq` 1, 2, 3 순서. 필드는 `seq, spec, qty, planned_start, priority`뿐(`note` 없음) |
| `planned_start` | **업로드 응답 `created_at`의 KST 날짜** + CSV 시각 + `+09:00`. 자정을 넘겨 발행해도 날짜는 업로드 날짜다. seq 2는 JSON `null` |
| `priority` | JSON 숫자. seq 2만 `1`, 나머지 `0` |

### 2.3 소비자

| 소비자 | 처리했다는 근거 | 기대 |
| --- | --- | --- |
| FMS | `ontrack/v1/fms/task`의 `status: PLANNED` 메시지(FMS는 계획 수신을 로그로 남기지 않는다) | `plan_id` = `PLAN-IT-261116-1730`인 task 7건, `plan_seq` 1, 1, 1, 1, 2, 3, 3 순서. CARGO 2대 × 2 leg = 4, CHASSIS 1대 × 1 leg = 1, PASSENGER 1대 × 2 leg = 2. seq 2는 `priority` 1, `planned_start` null. 나머지는 `planned_start`가 UTC(`…08:40:00Z`, `…08:50:00Z`) |
| 생산 시뮬레이터 | 미정(코드 없음). T3-18 계획 문서 기준 기대: 같은 `plan_id`로 seq 순서대로 투입, 같은 `plan_id` 재발행 시 중복 투입 없음 | 담당자가 로그 형식을 정해야 한다 |

- FMS 출력에는 `version`이 없다. FMS가 `version`을 읽는지는 FMS 담당자에게 확인하거나 FMS 로그를 추가해야 한다(**확인 필요**).

## 3. 17:30 절차

순서: 브로커 → 백엔드 → FMS → 생산 시뮬레이터 → 관찰자 → HTTP → 브로커·소비자 확인 → retained 확인.

0. **브로커를 정한다.**
   - 팀 브로커(`compose.yml` mqtt, 호스트 1883)에 보내면 retained 계획이 시험 계획으로 바뀐다. 팀에 알리고 쓴다.
   - 시험 뒤 지우려면 `mosquitto_pub -r -n -t ontrack/v1/plan/released`(빈 retained)를 보낸다.
1. **백엔드:** 계획 컨트롤러·CSV 검증기·V4 표가 합쳐진 빌드여야 한다.
   - 로그 `MQTT 발행 연결 <url> client_id=ontrack-pub-1`을 확인한다. 구독 연결 `MQTT 연결 … reconnect=false`도 같이 있어야 한다(client_id가 달라 서로 끊지 않음).
2. **FMS:** `FMS_MQTT_URL=<브로커>`로 실행한다. 로그 `FMS started: broker=… clientId=fms-1 agvs=[…]`을 확인한다.
3. **생산 시뮬레이터:** 실행하고 계획 토픽을 구독했다는 로그를 확인한다(형식 미정).
4. **관찰자**(브로커에서 본 것을 따로 기록, QoS 1로 구독):
   ```bash
   docker compose exec mqtt mosquitto_sub -i it-observer -q 1 -F '%I retained=%r qos=%q %t %p' -t 'ontrack/v1/#' | tee plan-it-broker.log
   ```
   - 관찰자 기록의 `retained=0`은 실시간으로 받은 메시지라서 정상이다. retained 확인은 7에서 한다.
5. **HTTP:**
   ```bash
   export T3_IT_OPERATOR_NO=…; export T3_IT_OPERATOR_PASSWORD=…
   BASE_URL=http://localhost:8080 bash tools/plan-it/plan-it-http.sh
   ```
   - 결과는 `build/plan-it-http/<시각>/`에 있다(`status.txt` + 응답 본문). 2.1과 비교한다.
6. **브로커·소비자:**
   - 관찰자 기록에서 `plan/released` 1건이 2.2와 맞는지 본다.
   - `fms/task` 7건이 2.3과 맞는지 본다.
   - 6번 재발행(409) 뒤에 `plan/released`가 하나 더 나오지 않았는지 본다.
7. **retained**(발행을 끝낸 뒤, 다시 발행하지 않고):
   ```bash
   docker compose exec mqtt mosquitto_sub -i "it-retained-$(date +%s)" -q 1 -C 1 -W 5 -F 'retained=%r qos=%q %p' -t ontrack/v1/plan/released
   ```
   - `retained=1 qos=1`이고 `plan_id`·`msg_id`가 6의 메시지와 같아야 한다.
   - FMS를 재시작하면 retained 계획으로 task 7건을 다시 낸다(FMS 상태는 메모리).
8. **기록:** 4장 표에 실제 값을 채운다. 토큰·비밀번호·쿠키는 적지 않는다.

## 4. 사전 실행 결과 (11/16 14:55 KST, 이 PC)

**환경**
- 격리 브로커: FMS compose `-p t3it-fms`의 Mosquitto 2.0.22, 호스트 1884. 팀 브로커(1883)의 retained를 덮어쓰지 않으려고 따로 썼다.
- FMS: `origin/feat/T3-10-fms`(a26220e)를 worktree로 꺼내 compose로 실행. 기준정보는 이 브랜치의 `docs/design/master-data`.
- 백엔드 부분: HTTP 계층 없이 `PlanBrokerIntegrationTest` 하네스를 썼다. 컨트롤러·CSV 검증기가 아직 브랜치에 없어서다.
  - 하네스 = 저장·목록·발행 서비스 + 일회용 PostgreSQL 17(V1·V2 + V4 변경안) + 실제 `PahoMessagePublisher`(client_id `ontrack-pub-it`).
  - 정상 CSV는 하네스가 최소한으로만 읽었다(실제 검증기가 아님).
- 명령: `T3_IT_MQTT_URL=tcp://localhost:1884 ./gradlew test --rerun --tests '*PlanBrokerIntegrationTest'`

| 항목 | 결과 | 비고 |
| --- | --- | --- |
| 저장 → 같은 파일 다시 | ✅ `duplicate` false → true, `created_at` 같음(`14:55:29.032+09:00`), 계획 1건 | 서비스 수준. HTTP 상태 코드는 미확인 |
| 목록 | ✅ `total` 1, 항목 `row_count` 3, `total` 4 | 서비스 수준 |
| 발행 | ✅ `RELEASED`, `released_at` = `14:55:29.124+09:00` = 메시지 `ts` | PUBACK을 받은 뒤 커밋 |
| 재발행 | ✅ `PlanAlreadyReleasedException`, `plan/released` 추가 발행 없음 | 409 변환은 컨트롤러 매핑 후 |
| 브로커가 받은 메시지 | ✅ 2.2와 일치. `seq` 1·2·3, `planned_start` `2026-11-16T17:40:00+09:00`·`null`·`2026-11-16T17:50:00+09:00`, `priority` 0·1·0 | 아래 원문 |
| retained (Paho, 새 client_id·cleanSession) | ✅ `retained=true`, `plan_id`·`msg_id` 같음 | |
| retained (`mosquitto_sub -q 1`, 새 client_id) | ✅ `retained=1 qos=1`, `msg_id` 같음 | |
| **FMS 처리** | ✅ `fms/task` PLANNED 7건. `plan_id` 같음, `plan_seq` 1,1,1,1,2,3,3. seq 2 `priority` 1·`planned_start` null, seq 1 `08:40:00Z`, seq 3 `08:50:00Z` | `version`은 FMS 출력에 없어 확인 불가 |
| FMS 재시작 후 retained 재수신 | ✅ 같은 task 7건을 다시 발행 | |
| 생산 시뮬레이터 | ⏳ 대기 | 코드 없음(T3-18) |
| HTTP 전체(업로드 201/200, 실패 CSV 400, 목록, 발행 200, 409, 404) | ⏳ 대기 | 컨트롤러·CSV 검증기·오류 매핑 미합류 |
| 실패 CSV 검증 | ⏳ 대기 | CSV 검증기 미합류 |

브로커가 받은 실제 메시지(`docs/design/fixtures/plan/plan-released-it.example.json`):

```json
{"msg_id":"2e395635-0146-37a0-981d-0006af829fa9","ts":"2026-11-16T14:55:29.124+09:00","plan_id":"PLAN-IT-261116-1730","version":1,"items":[{"seq":1,"spec":"CARGO","qty":2,"planned_start":"2026-11-16T17:40:00+09:00","priority":0},{"seq":2,"spec":"CHASSIS","qty":1,"planned_start":null,"priority":1},{"seq":3,"spec":"PASSENGER","qty":1,"planned_start":"2026-11-16T17:50:00+09:00","priority":0}]}
```

## 5. 남은 일

- 백엔드: `POST /api/plans`·`GET /api/plans`·`POST /api/plans/{plan_id}/releases` 컨트롤러, CSV 검증기, 오류 매핑(`PLAN_INVALID` 400, `CONFLICT` 409, `MQTT_UNAVAILABLE` 503 제안), V4 표 반영이 합쳐져야 3장 5번을 실행할 수 있다.
- FMS: `version` 처리 확인 방법(로그 또는 담당자 확인).
- 생산 시뮬레이터: 실행 방법, 계획 수신 로그 형식.
- 17:30에 팀 브로커를 쓸지, 시험 뒤 retained를 지울지 결정.
