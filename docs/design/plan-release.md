# 투입 계획 발행 (T3-11, S01·M10)

- 상태: **초안 (11/16)**. 표시는 `docs/design/plan-store.md`와 같다: **[계약]** interface.md, **[PM]** PM 결정, **[제안]** 팀 확인 필요.
- 범위: 발행 서비스, `plan/released` 메시지, MQTT 발행 구현. 컨트롤러·오류 매핑·API 문서는 부모 작업에서 맞춘다.
- `BODY_REGISTERED` 발행은 범위 밖이다(설비 DAS·시뮬레이터가 보낸다).

## 1. 파일

| 파일 | 하는 일 |
| --- | --- |
| `plan/service/PlanReleaseService` | `release(String planId, Long releasedBy)` → `PlanResponse`. `@Transactional` |
| `plan/dto/PlanReleasedMessage` | MQTT 본문. `of(StoredPlan, List<PlanLine>, Instant ts)` |
| `plan/mqtt/MessagePublisher` | 발행 인터페이스. `publish(topic, payload, qos, retained)`. PUBACK까지 기다린다 |
| `plan/mqtt/PahoMessagePublisher` | Paho 구현. client_id `ontrack-pub-${ONTRACK_SERVER_NO:1}` |
| `plan/mqtt/UnavailableMessagePublisher` | `ontrack.tracking.enabled=false`일 때. 항상 `NOT_SENT` |
| `plan/mqtt/PublishException` | `kind`: `NOT_SENT`, `UNCONFIRMED` |
| `plan/service/PlanAlreadyReleasedException`, `PlanPublishFailedException` | 409, 503용 예외 (매핑은 부모 작업) |
| `plan/config/PlanReleaseConfig` | 빈 연결 |
| `plan/repository/PlanRepository.markReleased` | `VALIDATED`→`RELEASED` 조건부 UPDATE |
| `plan/domain/StoredPlan.releaseMsgId()` | 계획마다 고정된 `msg_id` |

설정(모두 기본값이 있어 `application.yml`을 바꾸지 않았다):
- `ontrack.mqtt.publisher-client-id` 기본 `ontrack-pub-${ONTRACK_SERVER_NO:1}`
- `ontrack.mqtt.publish-ack-timeout` 기본 `5s`

## 2. 흐름과 트랜잭션

`PlanReleaseService.release`는 **한 DB 트랜잭션** 안에서 아래 순서로 진행한다.

1. `UPDATE production_plan SET status='RELEASED', released_at=? WHERE plan_id=? AND status='VALIDATED'`
   - 0행이면: 계획이 없으면 `404 NOT_FOUND` **[계약 §6]**, 있으면 이미 발행 → `409 CONFLICT` **[PM·계약 §6]**. MQTT로 보내지 않는다.
   - 1행이면 행 잠금이 걸린다. 같은 계획에 동시에 온 다른 발행은 UPDATE에서 기다린다.
2. 계획과 행을 `seq` 오름차순으로 읽어 메시지를 만든다.
3. `ontrack/v1/plan/released`에 retained, QoS 1로 보내고 PUBACK을 기다린다(최대 5초) **[계약 §2·§4, PM]**.
4. PUBACK을 받으면 커밋하고 `200` + 계획 1건(`PlanResponse`, `status: RELEASED`)을 돌려준다 **[제안]**.
   - 실패하면 예외 → 롤백 → `VALIDATED`, `released_at = NULL`. 성공을 돌려주지 않는다.

**동시 발행.** 두 번째 요청은 첫 트랜잭션이 끝날 때까지 기다렸다가 다시 판단한다.
- 첫 요청이 커밋했으면 0행 → `409`.
- 첫 요청이 MQTT 실패로 롤백했으면 두 번째가 이어서 발행한다.
- 어느 경우든 `RELEASED` 기록은 한 번이고, PUBACK 받은 메시지도 하나다.
- 대가: PUBACK을 기다리는 동안(최대 5초) 그 계획 한 행이 잠긴다. 다른 계획·목록 조회는 막지 않는다.

## 3. MQTT 실패와 재시도 [제안 — 팀 확인 필요]

| 실패 | 판단 근거 | 브로커 수신 | DB 상태 | 응답 제안 |
| --- | --- | --- | --- | --- |
| **보내기 전 실패** `NOT_SENT` | 연결 없음, 끊는 중, 닫힘, in-flight 가득(Paho 32104·32102·32111·32202), MQTT 끈 설정 | 받지 않음 | `VALIDATED` | `503 MQTT_UNAVAILABLE` "MQTT 브로커에 연결되지 않아 발행하지 못했습니다. 잠시 뒤 다시 발행해 주세요." |
| **수신 불명** `UNCONFIRMED` | 보낸 뒤 5초 안에 PUBACK 없음(Paho 32000), 보내는 중 끊김 등 그 밖의 오류 | 알 수 없음 | `VALIDATED` | `503 MQTT_UNAVAILABLE` "MQTT 브로커가 수신을 확인하지 않았습니다. 다시 발행해 주세요(같은 메시지로 다시 보내므로 두 번 투입되지 않습니다)." |

- 서버는 자동으로 다시 보내지 않는다. 사용자가 [발행]을 다시 누른다.
- **재시도는 새 릴리스가 아니다.** `msg_id`는 `UUID.nameUUIDFromBytes("ontrack/v1/plan/released|plan_id|version|file_hash")`라서 같은 계획을 다시 보내면 항상 같다.
  - 이 값을 DB에 저장하지 않아도 되도록 고정 값으로 만들었다.
  - `version`·`items`도 같다. `ts`만 재시도 시각으로 바뀐다.
  - 받는 쪽은 "같은 `msg_id`는 무시"(계약 §1)와 FMS의 "같은 version이면 무시"로 두 번째를 버린다.
- **수신 불명이 남기는 어긋남:** 실제로는 브로커가 받아 FMS가 계획을 받았는데, OnTrack은 `VALIDATED`로 남을 수 있다.
  - 사용자가 다시 발행하면 같은 메시지가 가서 받는 쪽은 무시하고, OnTrack은 `RELEASED`가 된다.
  - 다시 누르지 않으면 어긋난 채로 남는다.
- **더 정확히 하려면(부모 결정 필요):** 상태 `PUBLISHING`(또는 `RELEASE_UNCONFIRMED`)과 `release_attempted_at`을 V4에 더한다. 시간 초과 때 그 상태로 커밋하고, 화면에 "수신 확인 필요"를 보인다.
  - 이번 V4 변경안에는 넣지 않았다. 두 상태만 쓴다는 plans.md §3 결정과 화면에 영향이 있어서다.
- 상태 코드 `503`과 새 오류 코드 `MQTT_UNAVAILABLE`은 `interface.md` §6에 없는 **[제안]**이다. `kind`를 응답 `errors`에 넣을지는 정하지 않았다(지금은 메시지로만 구분).

## 4. 메시지 `ontrack/v1/plan/released`

- retained, QoS 1 **[계약 §2, PM]**. 본문 `{msg_id, ts, plan_id, version, items}`, 항목 `{seq, spec, qty, planned_start, priority}` **[계약 §3.6]**.
- `items`는 `seq` 오름차순이다. `note`는 넣지 않는다.
- `ts` = 발행 시각, `+09:00`, 밀리초 3자리.
- `planned_start` = 최초 업로드 시각의 **KST 날짜** + CSV 시각 + `+09:00`(초까지). 빈 값은 JSON `null` **[계약 §4]**.
  - 발행일이 업로드 다음 날이어도 업로드 날짜를 쓴다. 업로드 `2026-11-15T15:30:00Z`이면 날짜는 `2026-11-16`이다.
- `priority`: `보통` → `0`, `긴급` → `1`, JSON 숫자 **[계약 §4]**.
- `version`은 지금 항상 `1`이다. `UNIQUE(plan_id)`라 같은 `plan_id`는 새 버전 없이 409다(plan-store.md §2).

**FMS·생산 시뮬레이터에 전달할 예시.** 실제 코드(`PlanReleasedMessage` + Jackson)로 만든 출력이다. plans.md §2.5 형식의 5행 CSV를 2026-11-16 17:20:03 KST에 올리고 17:25:40 KST에 발행한 경우다. 이 `msg_id`는 그 CSV 바이트의 해시에서 나온 값이다.

```json
{"msg_id":"a0d1027f-6d9a-3de5-9726-19a237cd5298","ts":"2026-11-16T17:25:40.002+09:00","plan_id":"PLAN-261116-01","version":1,"items":[{"seq":1,"spec":"CARGO","qty":6,"planned_start":"2026-11-16T09:00:00+09:00","priority":0},{"seq":2,"spec":"PASSENGER","qty":2,"planned_start":"2026-11-16T09:12:00+09:00","priority":0},{"seq":3,"spec":"CARGO","qty":4,"planned_start":"2026-11-16T09:16:00+09:00","priority":0},{"seq":4,"spec":"WAV","qty":1,"planned_start":"2026-11-16T09:24:00+09:00","priority":1},{"seq":5,"spec":"CHASSIS","qty":1,"planned_start":null,"priority":0}]}
```

- `msg_id`는 UUID 형식이지만 버전 3(이름 기반)이다. 받는 쪽이 UUID 버전 4를 요구하면 확인이 필요하다 **[확인 필요: FMS `PlanParser`는 `msg_id`를 읽지 않는다고 plans.md §4.1에 적혀 있음]**.
- retained는 토픽당 마지막 메시지 하나다. 계획을 둘 이상 발행하면 나중에 붙은 구독자는 마지막 계획만 받는다(plans.md §4.2).

## 5. 시험

| 경우 | 테스트 |
| --- | --- |
| 토픽·retained·QoS·전체 JSON, seq 순서, 업로드일 ≠ 발행일, 응답 | `PlanReleasePostgresTest.발행하면_retained_QoS1로_…` |
| null 시각, 숫자 우선순위, note 없음 | `…우선순위는_JSON_숫자이고_…` |
| 재발행 409, 없는 계획 404 | `…이미_발행한_계획은_409…`, `…없는_계획은_404…` |
| 동시 발행(한 번만 발행, 하나는 409), 먼저 온 쪽 실패 시 기다리던 쪽 성공 | `…두_사람이_동시에_…`, `…먼저_온_발행이_MQTT에서_실패하면_…` |
| 보내기 전 실패 → VALIDATED, 재시도 성공 | `…보내기_전에_실패하면_…` |
| PUBACK 시간 초과 → VALIDATED, 재시도는 같은 `msg_id`·version | `…PUBACK_시간_초과는_…` |
| 실제 Mosquitto 2.0.22: retained 수신, 별도 client_id로 구독 연결 유지, 연결 없음 `NOT_SENT`, 브로커 정지(pause) 시 `UNCONFIRMED` | `PahoMessagePublisherTest` |

서비스 시험은 가짜 발행기(`plan/support/FakeMessagePublisher`)와 Testcontainers PostgreSQL 17(V1·V2 + V4 변경안)을 쓴다. Docker가 없으면 건너뛰고 CI에서는 항상 돈다.
