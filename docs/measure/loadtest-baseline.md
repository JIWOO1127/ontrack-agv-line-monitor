# OnTrack 부하 기준선 (개선 전) — 2026-12-03~04

> 표시: (측정) 직접 잰 값, (계산) 측정값으로 계산, (설정) 정해 준 값, (가정) 확인하지 않은 전제, 모름 = 확인 못 함.
> 절차: `docs/plan/T3-XXX.md` §4·§6. 원시 결과: `C:\study\ontrack-evidence\2026-12-03-loadtest\` (저장소 밖, 측정한 PC의 경로).

## 1. 세 줄 요약

1. ×1은 모든 기준 통과. ×10, ×20은 지연 기준(p99 ≤ 1초, 최대 < 5초, 10분 동안 증가 없음) 불통과 (측정).
2. 수집 처리량은 약 270~300건/s에서 멈췄다(측정). 목표 ×20 약 684건/s(계획 §2, 계산)의 약 40~44%다(계산).
3. JFR(재실행 ×10, 120초)에서 메시지 처리 스레드 `MQTT Call: ontrack-1`의 네이티브 샘플 84%가 `PgConnection.commit`이었다(측정).

## 2. 결과 표

| 배율 | 입력 건/s | 상태 지연 p50 / p95 / p99 / 최대 | 처음→마지막 1분 p99 | 처리 건/s | DB 커밋/s | 거짓 끊김 진짜 / 복제 | 사건 유실 진짜 / 복제 | 중복 | 판정 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| ×1 | 33.7 (계산) | 0.032 / 0.064 / 0.070 / 0.172 s | 0.069 → 0.070 s | 33.7 | 37.8 | 0 / - | 0 / - | 0 | 통과 |
| ×10 | 338.7 (계산) | 0.030 / 51.45 / 57.73 / 58.95 s | 0.072 → 58.75 s | 298.5 | 307.6 | 0 / 0 | 0 / 0 | 0 | 불통과 (p99, 최대, 증가) |
| ×20 | 677.3 (계산) | 177.8 / 213.2 / 214.5 / 215.8 s | 33.5 → 213.5 s | 269.7 | 273.3 | 0 / 0 | 1 / 13 | 0 | 불통과 (p99, 최대, 증가, 유실) |

- 지연·처음→마지막 1분 p99: (측정) `analyze.py`. 지연 = DB `last_received_at − last_ts`(메시지 ts ~ backend가 처리를 시작한 시각). UPSERT·커밋 시간은 빠진다.
  대상은 그 단계에서 보내고 있던 장비만(진짜 + 그 단계 `devices.csv`). ×1에는 머리줄만 있는 `x1/devices.csv`를 줘서 복제를 모두 뺐다.
- 입력 건/s: ×1은 샘플러가 본 초당 갱신 수(계산). ×10·×20은 발생기 보낸 수 ÷ 600초(측정: 183,011, 386,166) + ×1 값 33.7(계산).
  발생기는 두 단계 모두 유효(목표 대비 평균 1.0003, 0.9998, 90% 미만인 초 0개, 측정).
- 처리 건/s: 샘플러가 구간 안에서 본 상태 갱신 수 ÷ 구간 초 (계산). 샘플러는 최근 2초 안에 갱신된 행만 읽으므로, 같은 장비가 1초 안에 두 번 갱신되면 마지막 것만 잡힌다(한계).
- DB 커밋/s: `pg_stat_database.xact_commit` 증가량 ÷ 초 − 측정 쿼리 3/s(샘플러 2 + 끊김 감시 1) (계산).
- 거짓 끊김·유실·중복: `loadtest_count.py`(§5).
- 처리 한계와 목표의 차이: 처리량 약 270~300건/s(측정) vs 목표 ×20 약 684건/s(계산) → 목표의 약 40~44%(계산).

### 사건 지연 (QoS 1 사건, received_at − ts, 측정)

상태 지연보다 크다. 상태 지연만 보면 밀림을 작게 보게 된다.

| 배율 | 진짜 사건 건수 / p50 / p99 / 최대 | 복제 사건 건수 / p50 / p99 / 최대 |
| --- | --- | --- |
| ×1 | 372 / 0.014 / 0.105 / 0.107 s | - |
| ×10 | 411 / 0.067 / 213.0 / 213.0 s | 2,705 / 0.048 / 260.3 / 263.9 s |
| ×20 | 455 / 573.4 / 814.5 / 821.2 s | 5,507 / 537.5 / 820.8 / 824.9 s |

- 사건 표 4곳에서 ts가 단계 구간 안인 행(측정, `run/event-latency.sql`, 결과 `run/event-latency.txt`). 진짜 = ID가 `LT###-`로 시작하지 않음.
- backend 설정: 상태 구독 QoS 0(`MQTT_SNAPSHOT_QOS` 기본 0), 사건 구독 QoS 1(`application.yml`, 설정). 두 지연이 왜 이만큼 다른지는 확인하지 않았다(모름).
- 이후 조사에서 나온 설명(가정, 확인 안 함): 사건이 브로커의 inflight 20칸에 묶여, 칸이 빌 때만 흐르기 때문으로 보인다 → `loadtest-missing-events.md` §2.5, §5.

### 자원 (단계 구간, 측정. `run/resources.json`)

| 배율 | backend CPU | FMS CPU | DB CPU 평균 | 브로커 CPU 평균 | backend 작업 메모리 최대 | backend 힙 최대 / Old 처음→끝 | backend GC 시간 | 브로커 버림(누적) |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| ×1 | 1.3% | 1.0% | 1.1% | 0.2% | 321 MB | 81 MB / 32→33 MB | 0.014 s | 0 |
| ×10 | 10.6% | 5.0% | 6.8% | 1.9% | 448 MB | 106 MB / 33→56 MB | 0.196 s | 0 |
| ×20 | 7.5% | 9.7% | 6.5% | 3.3% | 402 MB | 104 MB / 57→59 MB | 0.188 s | 181,983 |

- CPU: 1코어 = 100% (PC 논리 16개). 프로세스는 `Get-Process` CPU 초 차이(1초), 컨테이너는 `docker stats`(5초).
- 힙: `jstat -gc` S0U+S1U+EU+OU. GC 시간: GCT 증가분.
- 브로커 버림: `$SYS/broker/publish/messages/dropped`(10초 주기). ×20 도중 01:30:42에 0보다 커졌고, 브로커 로그 `Outgoing messages are being dropped for client ontrack-1.`(01:30:34). ×10까지는 0.

### 단계 뒤 COMM_LOST 묶음 (발생기 멈춘 뒤 90초, 측정)

| 단계 뒤 | 복제 | 진짜 (0이어야 함) |
| --- | --- | --- |
| ×1 | 0 | 0 |
| ×10 | 288 | 0 |
| ×20 | 0 | 0 |

- ×10 뒤 288 = 그 단계 복제 306대 중 충전기 복제 18대(끊김 감시 대상 아님)를 뺀 수와 같다(계산).
- ×20 뒤 0: 90초 안에 판정이 나오지 않았다. 그때 backend는 약 215초 밀려 있었다(측정). 판정이 90초 뒤에 났는지는 세지 않았다.

## 3. 합격 기준 대비

| 기준 | ×1 | ×10 | ×20 |
| --- | --- | --- | --- |
| p99 ≤ 1 s | 통과 (0.070) | 불통과 (57.73) | 불통과 (214.5) |
| 최대 < 5 s | 통과 (0.172) | 불통과 (58.95) | 불통과 (215.8) |
| 10분 동안 지연 증가 없음 | 통과 | 불통과 | 불통과 |
| 거짓 끊김 0 | 통과 | 통과 | 통과 |
| 사건 유실 0 | 통과 | 통과 | 불통과 (진짜 1, 복제 13) |
| 사건 중복 0 | 통과 | 통과 | 통과 |

- ×20 유실 14건은 모두 01:28:18~01:28:22(5초 안)에 보낸 사건이다. 브로커가 버리기 시작한 시각(01:30:42)보다 앞이다. 원인: 모름. 증거: `run/evidence-missing-event/README.md`.
- 이후 조사로 원인을 확인했다 → `loadtest-missing-events.md` §0, §9.

## 4. 병목 근거 (JFR, 측정)

첫 JFR(×10, 01:23:32)은 0바이트로 실패했다(§7). 같은 환경에서 ×10을 한 번 더 돌려 떴다(§6).

- 파일 `run-jfr/x10/backend-x10-rerun.jfr`(915,567바이트), 01:59:03부터 120초, 기본 설정. 집계: `run-jfr/x10/jfr-findings.txt`.
- 메시지 처리 스레드 `MQTT Call: ontrack-1`
  - 네이티브 샘플 963개 중 808개(84%) `org.postgresql PgConnection.commit`, 154개(16%) `PgPreparedStatement.executeUpdate`(`JdbcTrackingRepository.saveEquipment` 120, `saveAgv` 30, `saveLine` 4).
  - CPU 샘플(`ExecutionSample`)은 전체 43개 중 36개.
- 잠금 대기(`JavaMonitorEnter`) 0건.
- 같은 시점 스레드 덤프: `run-jfr/x10/threads-015903.txt`(스레드 74개).
- 여기까지가 JFR에서 본 것이다. 이 결과를 넘어서는 원인 해석은 적지 않는다.

## 5. 측정 방법

- 진짜 공장 ×1: backend(8081), FMS, AGV 시뮬레이터, 생산 시뮬레이터(MQTT 출력)를 부하 전용 브로커 `lt-mqtt`(1884)에 붙여 계속 돌렸다. 계획 `PLAN-261122-01`(36대) 하나만 발행(사용자가 화면에서 직접).
- 복제 부하: `tools/loadtest/loadgen.py --scale N --duration 600 --workers 4 --port 1884`. 복제 1단위 = 설비 21 + 라인 몫 7(설비 status로) + AGV 6 + 사건 0.49건/s(계획 §5).
- 단계: ×1 → ×10 → ×20, 각 600초(설정), 사이에 발생기를 멈추고 90초(설정). 기준을 넘어도 멈추지 않았다(설정).
  - ×1 01:05:01~01:15:01, ×10 01:16:31~01:26:35, ×20 01:28:05~01:38:08 (KST, 측정. `run/stages.json`)
- 측정기(세 단계 내내 한 번 켬, `run/`)
  - `tools/loadtest/sampler.py`: 1초마다 상태 표 3개(최근 2초 갱신 행)와 `xact_commit`.
  - `tools/loadtest/recorder.py`: 진짜 공장 사건(QoS 1) msg_id·수신 시각, 브로커 `$SYS`.
  - `tools/loadtest/measure_proc.ps1`: backend·FMS CPU·작업 메모리, `lt-db`·`lt-mqtt`·`lt-redis` docker stats.
  - `jstat -gc -t <pid> 1000`(JDK 21): backend·FMS 힙.
  - `docs/measure/loadtest_count.py watch`: 1초마다 COMM_LOST인 ID를 읽어 바뀐 것만 기록.
- 분석: `tools/loadtest/analyze.py <run> --from --to --sampler-commits 3 --devices <단계>/devices.csv`, `docs/measure/loadtest_count.py count`.
- 단계 3분·7분 시점에 지연을 봐서, 처음 기준을 넘은 단계에서 JFR 120초를 뜨게 했다.

### 거짓 끊김·유실·중복 세는 기준 (`docs/measure/loadtest_count.py`)

DB는 SELECT만 한다. 같은 방법으로 다시 재려면 이 스크립트와 아래 명령을 쓴다.

```bash
# 측정 내내 (끊김 감시)
python docs/measure/loadtest_count.py watch --out <결과>/run --seconds 3300
# 모든 단계가 끝나고 backend 밀림이 풀린 뒤, 단계마다
python docs/measure/loadtest_count.py count --comm <결과>/run/comm.csv --from <시작 epoch> --to <끝 epoch> \
  --devices <결과>/run/x10/devices.csv --sent-dir <결과>/run/x10 --recorder <결과>/run/events.jsonl
```

- 거짓 통신 끊김: 단계 구간 [시작+10초, 끝] 안에서, 그 단계에 보내고 있던 장비가 COMM_LOST로 들어간 횟수. 보내고 있던 장비 = 진짜 장비 전부(ID가 `LT###-`로 시작하지 않음) + 그 단계 `devices.csv`의 복제 장비. 설비·라인 구역·AGV를 모두 본다(1초마다 상태 표 3개). 교차 확인으로 `equipment_event`(to_state COMM_LOST)·`alert`(type COMM_LOST) 행 수도 같이 낸다.
- 단계 뒤 묶음: 발생기를 멈춘 뒤 90초 안의 COMM_LOST 진입. 진짜 장비는 0이어야 한다.
- 사건 유실: 보낸 msg_id 중 DB에 없는 수(`analyze.reconcile`).
  - 진짜 공장 사건: 기록용 구독자가 구간 안에 받은 `vehicle/event`·`equip/+/event`·`fms/task`·`fms/assignment` ↔ `work_order_event`·`equip_event_message`·`fms_task_event`·`fms_task_assignment`.
  - 복제 사건: 발생기 `events-w*.csv`에서 발행이 접수된 것(rc=0) ↔ `equip_event_message`.
- 사건 중복: (a) 표 하나 안에서 같은 msg_id가 2행 이상(msg_id UNIQUE라 0이어야 하지만 확인), (b) 보낸 msg_id 하나가 사건 표 두 곳 이상에 저장. 참고로 구독자가 같은 msg_id를 두 번 받은 수(브로커 재전송)도 낸다.
- 셀 때: 모든 단계가 끝난 뒤, 진짜 설비 지연이 평소로 돌아온 것을 확인하고 셌다(01:47:53, 최대 0.05초, 측정).

## 6. JFR용 재실행 (결과 표에 넣지 않음)

첫 JFR이 실패해서(§7) JFR과 스레드 덤프만 얻으려고 ×10을 한 번 더 돌렸다. 아래 숫자는 참고용이다.

- 시작 조건(측정, 01:53): ×20의 밀림이 풀린 뒤. 최근 60초 상태 지연 p99 0.076초, 최근 3분 QoS 1 사건 지연 최대 0.082초.
- 구간 01:54:32~02:04:35(KST), `loadgen.py --scale 10`, 발생기 유효(183,011건, 목표 대비 평균 1.0003). 측정기는 `run-jfr/`에 다시 켰다.
- 30초마다 최근 60초 p99를 봐서, 270초 시점(01:59:02) p99 1.736초로 기준을 넘자 JFR 120초와 스레드 덤프 1회를 떴다(01:59:03). JFR 915,567바이트(02:01:08 확인).
- 구간 전체(측정): 상태 지연 p50 1.575 / p95 70.65 / p99 76.21 / 최대 77.86초, 처음→마지막 1분 p99 0.185→77.74초, 처리 288.4건/s, 커밋/s 295.4.
- 첫 측정 ×10과 같은 모양이다. 처음 몇 분은 기준 안이었다가 그 뒤 지연이 계속 늘었다(측정. 첫 측정은 3분 시점 p99 0.07초, 7분 시점 10.7초. 재실행은 240초 시점 0.079초, 270초 시점 1.736초).
- 이 실행에서는 앞 단계의 복제 행(646행)이 상태 표에 이미 있었다.

## 7. 진행 중 생긴 일

- `start-ltdb-backend.ps1` 첫 실행이 관리자 비밀번호 규칙 위반으로 실패했고, 다시 실행하니 `lt-db` 이름 충돌로 멈췄다. 사용자가 `lt-db`를 지우고 다시 실행해 성공했다. 스크립트는 "lt-db가 있으면 그대로 쓴다"로 고쳤다.
- 화면 연결 주소가 `frontend/vite.config.js`에 8080으로 고정돼 있어, 저장소 밖 설정(`session/vite.lt.config.js`, 8081, 포트 5174)으로 화면을 띄웠다. 발행 뒤 껐다. 측정 중에는 화면이 없었다.
- **측정 시작 전 PC 절전**: 2026-12-04 00:41:37~00:54:43(KST) 약 13분 동안 PC가 최신 대기 모드였다(측정, Windows 이벤트 Kernel-Power 506/507).
  - 깨어날 때 진짜 설비 13대가 COMM_LOST로 판정됐다가 바로 복구됐다(측정, `equipment_event` 00:54:42). 측정 구간 밖이라 결과에서 뺐다.
  - 차량 4대가 00:54:41 같은 시각에 등록됐다(측정, `work_order.registered_at`). 그 앞뒤는 약 2분 4초 간격이다. 깨어나며 밀린 등록이 한꺼번에 된 것으로 보인다(가정).
  - 그래서 측정 시작 시점(01:04:53)의 공장 상태가 계획과 달랐다: 등록 차량 13대(IN_PROGRESS), FMS 작업 COMPLETED 9·PLANNED 60, 배정 9건(측정, `run/factory-before-x1.txt`). 첫 AGV 배정은 00:54:41(발행 뒤 약 19분, 절전 13분 포함. run2 기준은 10.4분).
  - 이후 측정 동안 절전 막기(`session/keep-awake.ps1`, `SetThreadExecutionState`, 전원 설정은 안 바꿈)를 켰다. AC 전원(측정). 측정이 끝난 뒤 껐고, 00:58 이후 절전 이벤트(Kernel-Power 506/507)는 0건이었다(측정).
- `measure_proc.ps1`을 `powershell -File`로 띄우면 `-Pids 30628,36228`이 배열로 바뀌지 않아 실패했다. `-Command`로 다시 띄웠다. 첫 기록이 ×1 시작보다 139초 앞이라 단계 구간 안에 빠진 기록은 없다(측정).
- `analyze.py`는 샘플에 복제 장비가 있으면 `--devices`를 요구한다. ×1 분석은 ×10 시작 뒤에 해서, 머리줄만 있는 `x1/devices.csv`를 줬다.
- **JFR 첫 시도 실패**: ×10 7분 시점(01:23:32)에 `jcmd JFR.start duration=120s`는 성공(rc=0)했지만, 파일이 0바이트였다. 원인: JFR 기록 저장소가 기본값(사용자 임시 폴더, 경로에 한글 사용자 이름)이었다. 5초 시험으로 확인했다(측정): 기본 저장소로 뜨면 0바이트, `JFR.configure repositorypath=`로 한글 없는 경로를 지정하면 372,205바이트. 그 뒤 ×10을 다시 돌려 떴다(§6).
- 재실행 전 확인(측정, 01:53): 최근 60초 상태 지연 p99 0.076초·최대 0.090초, 최근 3분 QoS 1 사건 97건 지연 최대 0.082초, 브로커 버림 1분 평균 0.06. 브로커 저장 메시지 632개 vs 보관(retained) 618개로 14개 차이가 있었다. Mosquitto 2.0 `$SYS`에는 클라이언트별 대기열 값이 없어, 이 14개가 무엇인지는 모름.

## 8. 환경과 조건

- PC(측정): Intel Core i7-13620H(물리 10 / 논리 16), RAM 31.7 GB, NVMe SSD 512 GB(SAMSUNG MZVL8512HELU), Windows 11 Pro 10.0.26200. AC 전원.
- 코드(측정): origin/main `c325678c9998d02308ccf61e432e893ebfac1772`(2026-11-24, #174), 작업 폴더 `C:\study\wt-baseline`(detached).
- 버전(측정): Docker 29.9.2(Docker Desktop, 컨테이너 CPU 16·메모리 15.5 GiB), Java 21.0.13(temurin, jar 실행·jstat·jcmd), Python 3.11.9, paho-mqtt 2.2.0, PostgreSQL 17(`postgres:17`), Mosquitto 2.0.22, Redis 7.4.
- 컨테이너(설정): `lt-db`(127.0.0.1:5434), `lt-mqtt`(127.0.0.1:1884, main의 `infra/mosquitto/mosquitto.conf`, `max_queued_messages 50000`), `lt-redis`(127.0.0.1:6380).
- backend(설정): main jar, `SERVER_PORT=8081`, `DB_URL=jdbc:postgresql://localhost:5434/team3`, `MQTT_URL=tcp://localhost:1884`, `MASTER_DATA_DIR=<결과>/master-data-x20`(`master_copy.py --scale 20`, 설비 +532·AGV +114), `MASTER_DATA_LOAD_TO_DB=false`. 나머지는 기본값.
- FMS(설정): main jar, **main 기본값 그대로**(점유·배차 기록 보관·2구간 선행 대기 켜짐, T3-115). 바꾼 것: `FMS_MQTT_URL=tcp://localhost:1884`, `FMS_MASTER_DATA_DIR=docs/design/master-data-loop`, `FMS_JOURNAL_REDIS_URL=redis://localhost:6380`.
  - **11/22 측정과 설정이 다르다**: 11/22은 리허설과 같게(T3-115 전 기본값) 띄웠다.
- 시뮬레이터(설정): `python -m agv --port 1884`, `python -m production --output mqtt --port 1884`, 원본 `master-data-loop`.

## 9. 한계

- PC 한 대: 발생기·backend·FMS·DB·브로커·시뮬레이터·측정기가 같은 PC에서 돈다.
- 화면·WebSocket 구독자는 측정 중 띄우지 않았다(화면 부하 제외).
- 상태 지연은 backend가 처리를 시작한 시각까지만 잰다(UPSERT·커밋 시간 빠짐). 사건 지연(§2)은 DB 저장 시각까지다.
- 라인 7개 몫은 설비 status로 보냈다(계획 Q1). 복제 사건은 `JUDGMENT`만, `equip_event_message` 1행만 쓴다.
- 한 환경에서 연속으로 쟀다. 앞 단계의 복제 행이 상태 표에 남는다(×10 뒤 복제 306행, ×20 뒤 합계 646행. ×20은 단위 2~10을 같은 ID로 다시 쓴다).
- 측정 시작 전 절전 때문에 공장 상태가 계획과 달랐다(§7).
- 측정 쿼리가 DB에 1초마다 3개 커밋을 더한다(커밋/s에서 뺐다).
- 샘플러는 최근 2초 안에 갱신된 행만 읽는다. 1초 안에 두 번 갱신되면 마지막 것만 잡힌다.
- ×20은 ×10의 밀림이 다 풀리지 않은 채 시작했다(×20 첫 1분 p99 33.5초). ×20의 숫자에는 ×10에서 넘어온 밀림이 섞여 있다.

## 참고

- 11/22에 같은 도구로 잰 측정이 있다(`C:\study\ontrack-evidence\2026-11-22-loadtest\`). 그때는 계획을 발행하지 못해 진짜 공장이 차량 없이 돌았고 FMS 설정도 달라, 이번 숫자와 비교하지 않는다.
