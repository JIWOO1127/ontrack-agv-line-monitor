# 수집 처리 요약 로그 (`ingest_stats`) 형식

> 이슈 #5 (계획 `docs/plan/1-ingest-reliability.md` PR4-a). 측정 스크립트가 이 형식을 읽는다.
> **키는 더하기만 한다. 지우거나 이름을 바꾸지 않는다.** 바꾸면 스크립트가 깨진다.

## 1. 어디에, 얼마나 자주

- 로거: `com.sfaas3.team3.tracking.config.TrackingRunner`, 수준 INFO, 스레드 `tracking-ingest-stats`.
- 주기: 설정 `ontrack.tracking.stats-log-interval`(환경 변수 `TRACKING_STATS_LOG_INTERVAL`), 기본 `10s`.
  - `0`이면 요약 로그를 끈다. 개수는 그대로 센다.
  - 음수면 앱이 시작하지 않는다(`TrackingRunner` 생성 때 `IllegalArgumentException`).
- 첫 줄은 앱이 켜지고 한 주기 뒤에 나온다.

## 2. 형식

한 줄이다. 맨 앞은 `ingest_stats`이고, 그 뒤는 공백으로 나눈 `key=value`다. 키와 값은 영문과 숫자만 쓰고, 값에 공백이 없다.

```
ingest_stats period_s=10 recv_state=… ok_state=… dup_state=… stale_state=… rej_state=… fail_state=… recv_event=… ok_event=… dup_event=… stale_event=… rej_event=… fail_event=… fail_transient=… fail_nontransient=… fail_other=… rej_MALFORMED=… rej_UNKNOWN_TOPIC=… rej_MISSING_FIELD=… rej_UNKNOWN_ID=… rej_INVALID_VALUE=… rej_FUTURE_TS=…
```

- 키 순서는 위와 같다. 값이 0이어도 모든 키를 적는다.
- `period_s`는 설정한 주기(초)다. 1초보다 작으면 소수로 적는다(예: `0.5`).
- **나머지 값은 모두 앱이 시작한 뒤의 누적이다.** 요약 로그를 찍어도 0으로 돌아가지 않는다.
  주기 값은 읽는 쪽이 앞 줄과의 차이로 구한다. 앱을 다시 켜면 값이 0부터 다시 시작한다.

### 2.1 키

| 키 | 뜻 |
| --- | --- |
| `recv_<종류>` | 받은 수. `handle`을 부르기 전에 센다 |
| `ok_<종류>` | 반영한 수. `handle`이 `ACCEPTED`로 정상 반환한 뒤에 센다. 그때는 트랜잭션 프록시가 커밋까지 끝낸 뒤다 |
| `dup_<종류>` | 중복으로 버린 수(`DUPLICATE`) |
| `stale_<종류>` | 옛 값이라 반영하지 않은 수(`STALE`, 예: 옛 revision의 task) |
| `rej_<종류>` | 검사에서 거부한 수(`REJECTED`) |
| `fail_<종류>` | `handle`이 예외로 끝난 수(저장 실패, 커밋 실패, 코드 오류). 이때 ERROR 로그 `메시지 저장 실패 topic=… msg_key=…`가 같이 남는다 |
| `fail_transient` | 실패 중 Spring `TransientDataAccessException` 계열 |
| `fail_nontransient` | 실패 중 Spring `NonTransientDataAccessException` 계열 |
| `fail_other` | 실패 중 그 밖(예: 커밋 실패 `TransactionSystemException`, 코드 오류) |
| `rej_<이유>` | 거부 이유별 수. `RejectReason` 값 전부. `TrackingService`가 이미 세는 값을 읽는다 |

- 종류(`<종류>`)는 토픽 끝으로 나눈다.
  - `state`: 토픽이 `/status`, `/data`, `/state`로 끝남. 설비 status·data, 라인 status, AGV state다. `TrackingRunner.SNAPSHOT_TOPICS`와 같은 묶음이다.
  - `event`: 그 밖. 설비 event, 차량 event, `fms/task`, `fms/assignment`다.
- 실패 종류는 맨 바깥 예외만 보고 Spring 분류대로 나눈다(`IngestStats.classify`).
  - **`nontransient`는 Spring 분류일 뿐이다. "다시 해도 소용없다"는 뜻이 아니다.**
  - **DB 연결 실패가 여기에 들어간다.** `CannotGetJdbcConnectionException`의 상위 클래스를 따라가면 `DataAccessResourceFailureException` → `NonTransientDataAccessResourceException` → `NonTransientDataAccessException`이다(spring-jdbc·spring-tx 7.0.10을 javap로 확인).
  - 커밋 실패 `TransactionSystemException`은 `DataAccessException`이 아니다. 그래서 `other`로 센다.
  - 두 경우 모두 `IngestStatsTest`에 테스트로 고정했다.

## 3. 검산식

종류마다 아래가 맞아야 한다.

```
recv_<종류> = ok_<종류> + dup_<종류> + stale_<종류> + rej_<종류> + fail_<종류>
rej_state + rej_event = rej_MALFORMED + rej_UNKNOWN_TOPIC + rej_MISSING_FIELD + rej_UNKNOWN_ID + rej_INVALID_VALUE + rej_FUTURE_TS
fail_state + fail_event = fail_transient + fail_nontransient + fail_other
```

- **처리 중인 메시지가 없을 때만 정확히 맞는다.**
- 실행 중에는 한 줄 안에서 `recv`가 결과 합보다 처리 중인 수만큼 클 수 있다. 지금은 콜백 스레드가 1개라 최대 1이다.
- `rej_<이유>`는 `handle` 안에서, `rej_<종류>`는 `handle`이 반환된 뒤에 센다. 그래서 둘째 식도 실행 중에는 1만큼 어긋날 수 있다.
- 칸마다 따로 읽으므로 한 줄이 한 순간의 값이 아니다(잠금 없음).

## 4. 로그 식별자 `msg_key`

- 값은 중복 판단 키와 같다.
  - 사건·설비·라인·FMS 메시지는 `msg_id`다.
  - AGV state는 `agv:{serialNumber}:{headerId}:{timestamp}`다.
- 파싱 전에 거부되었거나 키 필드가 비었으면 `unknown`이다.
- 메시지마다 INFO를 찍지 않는다. 지금 있는 WARN과 ERROR 끝에만 덧붙인다(앞 문구는 그대로다).
  - 거부: `메시지 거부 topic=… <이유>: <설명> msg_key=…` (`TrackingService`)
  - 저장 실패: `메시지 저장 실패 topic=… msg_key=…` (`TrackingRunner`). 예외가 트랜잭션 프록시 밖으로 나와 키를 모르므로, **실패 때만** payload를 다시 파싱해 키를 얻는다.

## 5. 한계

- **기준정보가 비었을 때**(미등록 상태) 모르는 ID 거부는 메시지마다 WARN을 남기지 않는다. 요약만 남긴다(`UnregisteredRejectLog`, 기존 동작). 그래서 이때는 `msg_key`가 로그에 나오지 않는다. 개수는 `rej_UNKNOWN_ID`와 `rej_<종류>`에 들어간다.
- **실패 분류는 맨 바깥 예외만 본다.** 다른 예외 안에 감싸인 DB 예외(cause로 들어 있는 `DataAccessException`)는 `fail_other`로 센다.
- `ok`는 커밋까지 성공했다는 뜻이다. 브로커 응답(PUBACK)을 보냈는지는 세지 않는다. 지금은 `messageArrived`가 반환되면 Paho가 응답한다.
- `fail`이어도 메모리와 화면 알림은 이미 바뀌었을 수 있다. 중복 기억에도 이미 들어가 있다. 이것은 기존 동작이고(계획 1.4), 이 로그는 그것을 보이게만 한다.
- 메시지마다 하는 일은 `LongAdder` 증가 2번과 토픽 `endsWith` 최대 3번이다. 비용은 "작다"로 추정만 했다(가정). 눈금 맞추기 측정에서 확인한다.
