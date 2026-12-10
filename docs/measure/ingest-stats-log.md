# 수집 처리 요약 로그 (`ingest_stats`) 형식

> 이슈 #5 (계획 `docs/plan/1-ingest-reliability.md` PR4-a), 상태 지연 키는 이슈 #6 (PR4-b), 브로커 dropped 키는 이슈 #7 (PR4-c), 상태 저장 방식·묶음 저장 키는 이슈 #29 (PR2 2-d). 측정 스크립트가 이 형식을 읽는다.
> **키는 더하기만 한다. 지우거나 이름을 바꾸지 않는다.** 바꾸면 스크립트가 깨진다.

## 1. 어디에, 얼마나 자주

- 로거: `com.sfaas3.team3.tracking.config.TrackingRunner`, 수준 INFO, 스레드 `tracking-ingest-stats`.
- 주기: 설정 `ontrack.tracking.stats-log-interval`(환경 변수 `TRACKING_STATS_LOG_INTERVAL`), 기본 `10s`.
  - `0`이면 요약 로그를 끈다. 개수는 그대로 센다.
  - 음수면 앱이 시작하지 않는다(`TrackingRunner` 생성 때 `IllegalArgumentException`).
- 첫 줄은 앱이 켜지고 한 주기 뒤에 나온다.
- **`batch` 모드에서는 앱을 끌 때 한 줄을 더 남긴다**(#29, 마지막 저장 뒤). 이 줄은 주기 줄이 아니다.
  - 스레드가 `tracking-ingest-stats`가 아니라 종료 스레드다. `period_s`는 설정 값 그대로이고 실제 간격은 그보다 짧다.
  - 그래서 이 줄의 `lat_p*_s`·`lat_pmax_s`는 앞 줄 뒤부터 끌 때까지의 값이다.
  - 요약 로그를 껐으면(`0`) 이 줄도 남기지 않는다. `immediate` 모드는 남기지 않는다(지금까지와 같다).

## 2. 형식

한 줄이다. 맨 앞은 `ingest_stats`이고, 그 뒤는 공백으로 나눈 `key=value`다. 키와 값은 영문과 숫자만 쓰고, 값에 공백이 없다.

```
ingest_stats period_s=10 recv_state=… ok_state=… dup_state=… stale_state=… rej_state=… fail_state=… recv_event=… ok_event=… dup_event=… stale_event=… rej_event=… fail_event=… fail_transient=… fail_nontransient=… fail_other=… rej_MALFORMED=… rej_UNKNOWN_TOPIC=… rej_MISSING_FIELD=… rej_UNKNOWN_ID=… rej_INVALID_VALUE=… rej_FUTURE_TS=… lat_n=… lat_neg=… lat_max_s=… lat_p50_s=… lat_p95_s=… lat_p99_s=… lat_pmax_s=… lat_le_s=0.01,0.015,…,700 lat_b=…,… broker_dropped=… broker_dropped_inc=… state_write_mode=… flush_n=… flush_ok=… flush_fail=… flush_fail_transient=… flush_fail_nontransient=… flush_fail_other=… flush_fail_streak=… flush_rows_equip=… flush_rows_line=… flush_rows_agv=… flush_rows_event=… flush_rows_dropped=… flush_events_dropped=… flush_keys_separate=… flush_pending=… flush_pending_events=… flush_ms_sum=… flush_ms_max=… save_lat_n=… save_lat_max_s=… save_lat_b=…,…
```

- 키 순서는 위와 같다. 값이 0이어도 모든 키를 적는다.
- `period_s`는 설정한 주기(초)다. 1초보다 작으면 소수로 적는다(예: `0.5`).
- **나머지 값은 `lat_p50_s`·`lat_p95_s`·`lat_p99_s`·`lat_pmax_s`를 빼고 모두 앱이 시작한 뒤의 누적이다.** 요약 로그를 찍어도 0으로 돌아가지 않는다.
  주기 값은 읽는 쪽이 앞 줄과의 차이로 구한다. 앱을 다시 켜면 값이 0부터 다시 시작한다.
  예외: `broker_dropped`는 앱이 아니라 **브로커**가 시작한 뒤의 누적이다(2.3).
- `lat_*` 키(#6)는 기존 키 뒤에 붙였다. 기존 키의 순서와 뜻은 그대로다.
- `broker_*` 키(#7)는 `lat_b` 뒤에 붙였다. 기존 키의 순서와 뜻은 그대로다.
- `state_write_mode`, `flush_*`, `save_lat_*` 키(#29)는 `broker_dropped_inc` 뒤, 줄 맨 끝에 붙였다. 기존 키의 순서와 이름은 그대로다. 뜻이 달라지는 것은 `batch` 모드의 `ok_state` 하나다(2.4).

### 2.1 키

| 키 | 뜻 |
| --- | --- |
| `recv_<종류>` | 받은 수. `handle`을 부르기 전에 센다 |
| `ok_<종류>` | 반영한 수. `handle`이 `ACCEPTED`로 정상 반환한 뒤에 센다. 그때는 트랜잭션 프록시가 커밋까지 끝낸 뒤다. **`batch` 모드의 `ok_state`는 커밋이 아니라 메모리 반영까지다**(2.4) |
| `dup_<종류>` | 중복으로 버린 수(`DUPLICATE`) |
| `stale_<종류>` | 옛 값이라 반영하지 않은 수(`STALE`, 예: 옛 revision의 task) |
| `rej_<종류>` | 검사에서 거부한 수(`REJECTED`) |
| `fail_<종류>` | `handle`이 예외로 끝난 수(저장 실패, 커밋 실패, 코드 오류). 이때 ERROR 로그 `메시지 저장 실패 topic=… msg_key=…`가 같이 남는다 |
| `fail_transient` | 실패 중 Spring `TransientDataAccessException` 계열 |
| `fail_nontransient` | 실패 중 Spring `NonTransientDataAccessException` 계열 |
| `fail_other` | 실패 중 그 밖(예: 커밋 실패 `TransactionSystemException`, 코드 오류) |
| `rej_<이유>` | 거부 이유별 수. `RejectReason` 값 전부. `TrackingService`가 이미 세는 값을 읽는다 |

| `lat_n` | 상태 지연 표본 수(누적). `lat_b` 합과 같다. 2.2 |
| `lat_neg` | 그중 지연이 음수인 수(누적). 2.2 |
| `lat_max_s` | 지연 최대(누적, 정확한 값, 초, ms까지). 표본이 없으면 `-` |
| `lat_p50_s` `lat_p95_s` `lat_p99_s` | **이번 주기**(앞 줄 뒤) 백분위가 든 칸의 위 경계(초). 표본이 없으면 `-`, 넘침 칸이면 `inf` |
| `lat_pmax_s` | **이번 주기**에 수가 늘어난 가장 높은 칸의 위 경계(초). 주기 최대가 든 칸이다. 표본이 없으면 `-` |
| `lat_le_s` | 칸의 위 경계 목록(초, 쉼표). 매 줄 같다. 줄만 보고 `lat_b`를 읽을 수 있게 넣었다 |
| `lat_b` | 칸별 표본 수(누적, 쉼표). 칸 수 = 경계 수 + 1(마지막은 넘침 칸) |
| `broker_dropped` | 마지막으로 받은 브로커 dropped 값. **브로커 전체 누적**(브로커가 시작한 뒤)이라 다른 클라이언트의 버림도 들어간다. 못 받았거나 감시를 껐으면 `-`. 2.3 |
| `broker_dropped_inc` | OnTrack이 본 증가분의 누적(앱 시작 뒤, 비우지 않음 D19). **이번 주기의 증가분이 아니다.** 주기 값은 앞 줄과의 차이로 구한다. 2.3 |

- 종류(`<종류>`)는 토픽 끝으로 나눈다.
  - `state`: 토픽이 `/status`, `/data`, `/state`로 끝남. 설비 status·data, 라인 status, AGV state다. `TrackingRunner.SNAPSHOT_TOPICS`와 같은 묶음이다.
  - `event`: 그 밖. 설비 event, 차량 event, `fms/task`, `fms/assignment`다.
- 실패 종류는 맨 바깥 예외만 보고 Spring 분류대로 나눈다(`IngestStats.classify`).
  - **`nontransient`는 Spring 분류일 뿐이다. "다시 해도 소용없다"는 뜻이 아니다.**
  - **DB 연결 실패가 여기에 들어간다.** `CannotGetJdbcConnectionException`의 상위 클래스를 따라가면 `DataAccessResourceFailureException` → `NonTransientDataAccessResourceException` → `NonTransientDataAccessException`이다(spring-jdbc·spring-tx 7.0.10을 javap로 확인).
  - 커밋 실패 `TransactionSystemException`은 `DataAccessException`이 아니다. 그래서 `other`로 센다.
  - 두 경우 모두 `IngestStatsTest`에 테스트로 고정했다.

### 2.2 상태 지연 히스토그램 (#6 PR4-b)

**무엇을 재나.** 지연 = 수신 시각(서버 시계) − 메시지 `ts`. DB 방식 `last_received_at − last_ts`와 같은 두 시각이다.
- 수신 시각은 `handle`이 그 메시지의 처리를 시작한 때다(파싱·검사 뒤, `TrackingService.handle`의 `clock.instant()`). **브로커 도착 시각이 아니라서, 앞 메시지를 기다린 대기 시간이 지연에 들어간다.**

**무엇이 들어가나(D20).**
- 설비 status, 라인 status, AGV state 중 `handle`이 반영한 것(ACCEPTED)만 들어간다.
- 설비 data(DB에 안 씀)와 사건(설비 event, 차량 event, `fms/*`)은 넣지 않는다.
- 거부, 중복, 옛 값은 넣지 않는다.
- **그래서 `lat_n`은 `ok_state`와 다르다.** `ok_state`에는 설비 data가 들어가지만 `lat_n`에는 들어가지 않는다. 반대로 커밋 단계에서 실패한 상태 메시지는 `lat_n`에 들어가고 `ok_state`가 아니라 `fail_state`에 들어간다(아래 "기록 시점").

**기록 시점.** `TrackingService.handle`에서 `apply`(메모리 반영 → 저장 SQL → 화면 알림)가 끝난 뒤, 커밋 전이다.
- 저장 SQL이 `apply` 안에서 실패하면 예외로 기록 줄에 닿지 않는다. **기록되지 않는다.**
- 커밋은 트랜잭션 프록시가 `handle` 밖에서 한다. **커밋 단계에서 실패한 메시지는 기록된다.**

**칸.** 위 경계(초) 30개, 칸 31개(D24, 1–1.5–2–3–5–7 반복).

```
0.01 0.015 0.02 0.03 0.05 0.07 0.1 0.15 0.2 0.3 0.5 0.7 1 1.5 2 3 5 7 10 15 20 30 50 70 100 150 200 300 500 700
```

- 한 칸은 `(아래 경계, 위 경계]`다. 경계와 같은 값은 그 경계를 위 경계로 갖는 칸에 들어간다(예: 정확히 1초는 `0.7 ~ 1` 칸).
- 0번 칸은 0.01초 이하 전부다. **음수 지연도 0번 칸에 넣고 `lat_neg`로 따로 센다**(D22). 음수는 ts가 수신 시각보다 0~5초 미래일 때 생긴다. 5초를 넘으면 거부라 들어가지 않는다.
- 30번 칸(넘침)은 700초 초과다. 백분위가 여기 들면 `inf`로 적는다.
- 경계를 고른 이유: 기준선 범위(×1 p99 0.070초 ~ ×20 최대 215.8초, `loadtest-baseline.md` §2)를 덮고, 통과 기준 1초·5초를 경계로 넣었다.

**백분위 읽는 법.**
- 순위는 nearest-rank `ceil(p/100 × n)`번째다. `tools/loadtest/analyze.py`의 `percentile`과 같은 순위다.
- **보고되는 값은 그 순위의 표본이 든 칸의 위 경계다. 진짜 값은 그보다 작거나 같고, 그 칸의 아래 경계보다는 크다.**
- 통과 기준 "p99 ≤ 1초"는 구간 폭과 관계없이 그대로 판정된다: 1이 경계이므로 `lat_p99_s ≤ 1` ⇔ 진짜 p99 ≤ 1 (계산).
- **통과 기준은 "최대 5초 미만"인데, 칸은 "5초 이하"다.** 이 기준은 "5 위 칸(`lat_b`의 17번 칸부터)의 주기 차이가 모두 0"으로 판정한다. 그러면 정확히 5.000000000초인 표본은 5 이하 칸에 들어가 통과로 잡힌다. ns 단위라 실제로 나올 일은 거의 없다(가정).
- 주기 최대 `lat_pmax_s`도 칸의 위 경계다. 정확한 최대는 누적 `lat_max_s`뿐이다(비우지 않는 원칙, D19).
- **`lat_max_s`는 ms에서 반올림한 값이다**(ns 값을 소수 셋째 자리에서 `HALF_UP`, `LatencyHistogram.Snapshot.maxSeconds`). 그래서 "5초 미만" 판정에는 쓰지 않고 칸으로 판정한다(위 항목).

**칸별 최대 오차.** 진짜 값이 `(L, U]` 안이면 보고값은 `U`다. 보고값은 진짜 값보다 최대 `U − L`초, 비율로 최대 `U/L − 1`만큼 크다(계산).

| 칸 | 아래 경계 L (초과) | 위 경계 U (이하) | 폭 U − L (초) | 최대 과대 비율 U/L − 1 |
| --- | --- | --- | --- | --- |
| 0 | (없음, 음수 포함) | 0.01 | - | 정할 수 없음(아래 경계 없음) |
| 1 | 0.01 | 0.015 | 0.005 | 50% |
| 2 | 0.015 | 0.02 | 0.005 | 33% |
| 3 | 0.02 | 0.03 | 0.01 | 50% |
| 4 | 0.03 | 0.05 | 0.02 | 67% |
| 5 | 0.05 | 0.07 | 0.02 | 40% |
| 6 | 0.07 | 0.1 | 0.03 | 43% |
| 7 | 0.1 | 0.15 | 0.05 | 50% |
| 8 | 0.15 | 0.2 | 0.05 | 33% |
| 9 | 0.2 | 0.3 | 0.1 | 50% |
| 10 | 0.3 | 0.5 | 0.2 | 67% |
| 11 | 0.5 | 0.7 | 0.2 | 40% |
| 12 | 0.7 | 1 | 0.3 | 43% |
| 13 | 1 | 1.5 | 0.5 | 50% |
| 14 | 1.5 | 2 | 0.5 | 33% |
| 15 | 2 | 3 | 1 | 50% |
| 16 | 3 | 5 | 2 | 67% |
| 17 | 5 | 7 | 2 | 40% |
| 18 | 7 | 10 | 3 | 43% |
| 19 | 10 | 15 | 5 | 50% |
| 20 | 15 | 20 | 5 | 33% |
| 21 | 20 | 30 | 10 | 50% |
| 22 | 30 | 50 | 20 | 67% |
| 23 | 50 | 70 | 20 | 40% |
| 24 | 70 | 100 | 30 | 43% |
| 25 | 100 | 150 | 50 | 50% |
| 26 | 150 | 200 | 50 | 33% |
| 27 | 200 | 300 | 100 | 50% |
| 28 | 300 | 500 | 200 | 67% |
| 29 | 500 | 700 | 200 | 40% |
| 30 | 700 | (없음, `inf`) | - | 정할 수 없음(위 경계 없음) |

- 기준선 값을 이 칸에 넣으면(계산, `loadtest-baseline.md` §2): ×1 p50 0.032 → `0.05`, p95 0.064 → `0.07`, p99 0.070 → `0.07`, 최대 0.172 → `0.2`. ×1의 p95와 p99는 같은 칸이라 구분되지 않는다.
- 이 오차는 눈금 맞추기 측정에서 DB 쪽 지연 값도 같은 경계로 나눠 칸별 수를 비교하면 사라진다(계획 `docs/plan/1-ingest-reliability.md` "눈금 맞추기 측정").

### 2.3 브로커가 버린 메시지 수 (#7 PR4-c)

**무엇을 보나.** Mosquitto의 `$SYS/broker/publish/messages/dropped`. 브로커가 시작한 뒤 버린 PUBLISH 수(누적)다.
- **`$SYS`는 MQTT 표준이 아니다. 브로커마다 주제 이름이 다르다.** 이 구현은 Mosquitto 2.0.22 기준이다. 브로커나 버전을 바꾸면 주제 이름부터 다시 확인한다.
- **값은 브로커 전체 누적이다.** OnTrack 몫만이 아니라 다른 클라이언트의 버림도 들어간다. 어느 클라이언트 몫인지는 이 값으로 알 수 없다(브로커 로그 `Outgoing messages are being dropped for client …`로 본다).

**어떻게 받나(D23).**
- 처리용 연결(`ontrack-<번호>`)과 다른 MQTT 연결로 받는다. client id는 `ontrack-sys-<번호>`(설정 `ontrack.tracking.broker-watch.client-id`)다. cleanSession=true, QoS 0으로 이 주제 하나만 구독한다.
- 켜기/끄기: `ontrack.tracking.broker-watch.enabled`(환경 변수 `TRACKING_BROKER_WATCH_ENABLED`), 기본 `true`.
- 이 연결이 실패하거나 끊겨도 메시지 처리에는 영향이 없다. 연결에 실패하면 5초마다 다시 시도하고, 끊기면 Paho가 다시 붙는다(`PahoMessageSubscriber`).

**언제 오나 (측정, 2026-12-08).** 임시 `eclipse-mosquitto:2.0.22` 컨테이너로 95초 관찰했다. 설정은 저장소 `infra/mosquitto/mosquitto.conf`에서 `max_queued_messages`만 5로 바꿨다(버림을 일부러 만들려고). 35초쯤 끊긴 영속 세션에 QoS 1 메시지 20건을 보냈다.
- 구독하자마자 retain 값으로 현재 값이 온다(관찰: 0).
- **값이 바뀔 때만 발행된다.** 관찰에서 dropped는 구독 직후 0, 버림을 만든 뒤 15, 이렇게 두 번만 왔다. 같은 95초 동안 `sent`·`uptime`은 매 주기 왔다. **그러니 값이 안 온다고 감시가 멈춘 것이 아니다.**
- **실제 갱신 주기는 약 11초였다**(uptime 11, 22, 33 … 초). 설정은 기본값 `sys_interval 10`이다. 요약 줄 주기(10초)와 달라서 버림이 요약 줄에 한 줄 늦게 보일 수 있다.
- `sys_interval`이 0이거나 ACL로 `$SYS`가 막혀 있으면 값이 오지 않는다. 그때 요약 줄은 `broker_dropped=-`이다. 감시를 껐을 때도 `-`이다.

**받은 값을 다루는 규칙 (`BrokerDropWatcher`, D25).**

| 받은 값 | 하는 일 |
| --- | --- |
| 앱 시작 뒤 첫 값 | 시작점으로만 쓴다. 증가분 0, WARN 없음(INFO `브로커 dropped 시작점 broker_dropped=…`). OnTrack이 켜지기 전의 누적이라서다 |
| 직전보다 큼 | 차이를 `broker_dropped_inc`에 더한다. WARN `브로커가 메시지를 버렸다(브로커 전체 누적) broker_dropped=… inc=… broker_dropped_inc=…` |
| 직전과 같음 | 아무것도 하지 않는다 |
| 직전보다 작음 | 브로커 재시작으로 보고 그 값을 새 기준으로 삼는다. INFO `브로커 dropped 값이 줄어 초기화한다(브로커 재시작으로 봄) before=… broker_dropped=…`. 증가분은 그대로 둔다 |
| 0 이상의 정수가 아님 | 무시한다. WARN 한 줄 |

- 다시 연결한 뒤 받은 값은 시작점이 아니다. 직전 값과 비교한다. 그래서 끊긴 동안 생긴 버림도 센다.

**한계.**
- 재시작을 "값이 줄었다"로만 안다. 브로커가 재시작한 뒤 금방 버림이 많아져 다시 받은 값이 직전 값보다 크면, 재시작을 모르고 그 차이를 증가로 잘못 더한다.
- 줄어서 초기화할 때, 재시작 뒤 그 값까지 생긴 버림은 증가분에 넣지 않는다.
- 브로커 uptime(`$SYS/broker/uptime`)으로 재시작을 구분하는 방법은 나중 과제다. 지금은 구현하지 않는다.

### 2.4 상태 저장 방식과 묶음 저장 (#29, 계획 PR2 D36·D37)

**`state_write_mode`.** 설정 `ontrack.tracking.state-write-mode`(환경 변수 `TRACKING_STATE_WRITE_MODE`)의 값이다. `immediate`(기본) 또는 `batch`. 다른 값이면 앱이 시작하지 않는다.

| 방식 | 상태 메시지(설비 status·data, 라인 status, AGV state) | `ok_state`의 뜻 | 상태 저장 실패가 세어지는 곳 |
| --- | --- | --- | --- |
| `immediate` | `handle`(트랜잭션) 안에서 메시지마다 저장하고 커밋한다 | 커밋까지 끝남 | `fail_state`, `fail_<종류>` |
| `batch` | `handleState`(트랜잭션 없음)가 메모리에 반영하고 바뀜만 표시한다. 저장 스레드가 주기마다 한 번에 저장한다 | **메모리 반영까지.** DB에는 최대 1주기 뒤에 들어간다 | `flush_fail`, `flush_fail_<종류>`. `fail_state`는 늘지 않는다 |

- 사건(`*_event`)은 두 방식에서 같다(`handle`, 커밋까지).
- 검산식(3장)은 두 방식에서 그대로 맞는다.
- 상태 지연(`lat_*`, 2.2)의 정의도 그대로다(처리 시작 시각 − `ts`). `batch`에서는 저장 SQL이 처리 안에 없으므로 "저장 SQL에서 실패해 기록되지 않는" 경우가 없다.

**`immediate` 모드에서 새 키.** 모두 적는다. 값은 `state_write_mode=immediate`, `flush_*`와 `save_lat_n`은 `0`, `save_lat_max_s=-`, `save_lat_b`는 0이 31개다. 저장기가 없어서다. 이렇게 한 이유: 줄의 모양이 방식과 관계없이 같아야 읽는 쪽이 키가 있는지 따로 보지 않는다.

**키.** `flush_fail_streak`, `flush_keys_separate`, `flush_pending`, `flush_pending_events`는 **지금 값**이다. 나머지는 앱 시작 뒤 누적이다(D19).

| 키 | 뜻 |
| --- | --- |
| `flush_n` | 묶음 저장을 시도한 수 = `flush_ok` + `flush_fail`. **바뀐 것이 없어 DB를 부르지 않은 주기는 세지 않는다.** 한 행 실패로 행마다 다시 쓴 주기도 1번이다 |
| `flush_ok` | 커밋한 수(한 행 실패로 버린 행이 있어도 커밋했으면 여기) |
| `flush_fail` | 묶음 전체가 실패해 되돌린 수. 다음 주기에 다시 쓴다 |
| `flush_fail_transient` `flush_fail_nontransient` `flush_fail_other` | `flush_fail`을 `IngestStats.classify`로 나눈 것(2.1의 `fail_*`와 같은 분류). **DB가 꺼졌을 때는 `other`로 온다**(아래) |
| `flush_fail_streak` | 지금 연속으로 실패한 수. 성공하면 0 |
| `flush_rows_equip` `flush_rows_line` `flush_rows_agv` | 커밋한 상태 행 수(표별) |
| `flush_rows_event` | 커밋한 설비 상태 변화 이력(`equipment_event`) 행 수 |
| `flush_rows_dropped` | 한 행 실패(길이 초과·CHECK 위반)로 버린 행 수(상태 + 이력) |
| `flush_events_dropped` | 이력 큐 상한(`state-flush-event-queue-max`)을 넘어 버린 이력 수 |
| `flush_keys_separate` | 지금 "따로 쓰는 키" 수(한 행 실패가 난 뒤 본 묶음에서 떼어 낸 키) |
| `flush_pending` | 지금 저장을 기다리는 바뀜 표시 수(설비 + 라인 + AGV 키) |
| `flush_pending_events` | 지금 저장을 기다리는 이력 수 |
| `flush_ms_sum` `flush_ms_max` | 묶음 저장에 걸린 시간의 합·최대(ms, 꺼내기부터 커밋 또는 실패까지). 평균 = `flush_ms_sum` ÷ `flush_n` |
| `save_lat_n` | 저장까지의 지연 표본 수 = 커밋한 상태 행 수. `save_lat_b` 합과 같다 |
| `save_lat_max_s` | 저장까지의 지연 최대(누적, 초, ms까지). 표본이 없으면 `-` |
| `save_lat_b` | 칸별 표본 수(누적, 쉼표). **칸 경계는 `lat_le_s`와 같다**(2.2) |

- **저장까지의 지연(`save_lat`) = 커밋한 시각 − 그 키를 처음 바뀜으로 표시한 시각.** 커밋한 상태 행마다 1개다. 이력 행은 넣지 않는다.
  - `last_received_at`으로 재지 않는다. 끊김으로 바뀐 행은 그 시각이 옛 값이라 지연이 크게 잘못 나온다.
  - 실패 뒤 다시 쓴 행은 기다린 시간이 들어간다.
  - 주기 백분위 키(`save_lat_p*`)는 없다. 필요하면 두 줄의 `save_lat_b` 차이로 구한다.
- 통과 기준(p99 ≤ 1초, 최대 < 5초)은 `lat_*`로 판정한다. `save_lat_*`는 판정에 넣지 않고 따로 본다.
- 새 키의 이름은 `rej_`·`fail_`로 시작하지 않는다. 값은 비우지 않고(없으면 `-`) 공백이 없다. `tools/loadtest/ingest_log.py`는 모르는 키를 무시한다(테스트 `test_reads_line_with_state_flush_keys_and_ignores_them`). 이 스크립트가 `flush_*`를 뽑게 하는 일은 아직 하지 않았다.

**DB가 꺼졌을 때 오는 예외 (측정, 2026-12-10, `StateBatchDbDownSpringTest`, `postgres:17` 컨테이너를 끔, Hikari `connection-timeout` 500ms).**
- 끈 직후 1번: `TransactionSystemException: JDBC rollback failed`(쓰다가 끊겨 롤백도 실패). 풀에 남은 커넥션으로 쓰기 시작한 경우다. 실행에 따라 나오지 않기도 했다. 예외 사슬은 확인하지 못했다(확인 필요).
- 그 뒤 계속: `CannotCreateTransactionException` ← `java.sql.SQLTransientConnectionException`(SQLState `08001`) ← `PSQLException`(`08001`) ← `ConnectException` 또는 `EOFException`.
- **둘 다 `DataAccessException`이 아니어서 `flush_fail_other`로 센다.** `flush_fail_transient`·`flush_fail_nontransient`는 늘지 않는다.
- DB가 응답 없이 멈춘 경우(연결은 되는데 답이 없음)는 재지 않았다.

## 3. 검산식

종류마다 아래가 맞아야 한다.

```
recv_<종류> = ok_<종류> + dup_<종류> + stale_<종류> + rej_<종류> + fail_<종류>
rej_state + rej_event = rej_MALFORMED + rej_UNKNOWN_TOPIC + rej_MISSING_FIELD + rej_UNKNOWN_ID + rej_INVALID_VALUE + rej_FUTURE_TS
fail_state + fail_event = fail_transient + fail_nontransient + fail_other
lat_n = lat_b 의 합
lat_neg ≤ lat_b 의 0번 칸
flush_n = flush_ok + flush_fail
flush_fail = flush_fail_transient + flush_fail_nontransient + flush_fail_other
save_lat_n = save_lat_b 의 합
```

- **처리 중인 메시지가 없을 때만 정확히 맞는다.**
- 실행 중에는 한 줄 안에서 `recv`가 결과 합보다 처리 중인 수만큼 클 수 있다. 지금은 콜백 스레드가 1개라 최대 1이다.
- `rej_<이유>`는 `handle` 안에서, `rej_<종류>`는 `handle`이 반환된 뒤에 센다. 그래서 둘째 식도 실행 중에는 1만큼 어긋날 수 있다.
- 칸마다 따로 읽으므로 한 줄이 한 순간의 값이 아니다(잠금 없음).
- `lat_n = lat_b 합`은 실행 중에도 항상 맞는다(한 줄의 `lat_n`을 그 줄의 `lat_b`에서 더해 만든다). `lat_neg ≤ 0번 칸`도 항상 맞는다(기록은 칸 → 음수 순서, 읽기는 음수 → 칸 순서).
- `lat_n`과 `ok_state`는 같지 않다(2.2).
- `flush_*` 식은 저장이 돌고 있지 않을 때만 정확히 맞는다(칸마다 따로 읽는다). `save_lat_n = save_lat_b 합`은 항상 맞는다.
- `save_lat_n`은 `flush_rows_equip + flush_rows_line + flush_rows_agv`와 같아야 한다. 저장이 도는 중에 읽으면 한 묶음만큼 어긋날 수 있다.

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
- `ok`는 커밋까지 성공했다는 뜻이다(`batch` 모드의 `ok_state`는 메모리 반영까지, 2.4). 브로커 응답(PUBACK)을 보냈는지는 세지 않는다. 지금은 `messageArrived`가 반환되면 Paho가 응답한다.
- `fail`이어도 메모리와 화면 알림은 이미 바뀌었을 수 있다. 중복 기억에도 이미 들어가 있다. 이것은 기존 동작이고(계획 1.4), 이 로그는 그것을 보이게만 한다.
- 메시지마다 하는 일은 `LongAdder` 증가 2번과 토픽 `endsWith` 최대 3번이다. 비용은 "작다"로 추정만 했다(가정). 눈금 맞추기 측정에서 확인한다.
- 상태 지연(#6)은 반영된 상태 메시지마다 `instanceof` 최대 3번, 경계 30개 이진 탐색, `LongAdder` 증가 1~2번, `LongAccumulator` 1번을 더한다. 비용은 위와 같이 추정만 했다(가정).
- **상태 지연은 커밋 단계에서 실패한 메시지도 센다**(2.2 "기록 시점"). 저장 SQL에서 실패한 메시지는 세지 않는다.
- **백분위는 칸 폭만큼 거칠다**(2.2 표). 정확한 값은 누적 최대 `lat_max_s`뿐이다.
- 상태 지연은 UPSERT·커밋 시간을 포함하지 않는다. 사건 지연은 재지 않는다.
- DB 방식(`tools/loadtest/sampler.py`)은 장비마다 2초 창의 마지막 행만 본다. 앱 히스토그램은 반영한 상태 메시지 전부를 센다. 그래서 표본 수가 다르다.
- **브로커 dropped(#7)는 브로커 전체 누적이다.** OnTrack이 받을 메시지가 버려졌다는 뜻만은 아니다. 재시작 판단의 한계는 2.3에 적었다.
