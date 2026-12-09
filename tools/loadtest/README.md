# 부하 시험 도구 (loadtest, T3-XXX)

"실제 대형 공장 규모에서 OnTrack 수집 경로가 버티는가"를 재는 도구다. 계획·근거·측정 절차는 [docs/plan/T3-XXX.md](../../docs/plan/T3-XXX.md).

진짜 공장 ×1(시뮬레이터·FMS)은 그대로 돌리고, 그 위에 **복제 장비** (N−1)단위를 얹는다.
배속(시간 압축)은 하지 않는다. 장비 ID를 복제하고, `ts`는 보내는 순간, `msg_id`는 매번 새로 만든다.

## 파일

| 파일 | 하는 일 |
| --- | --- |
| `loadgen.py` | 부하 발생기. 복제 장비의 status·state·사건을 MQTT로 보내고, 초마다 보낸 건수를 남긴다 |
| `master_copy.py` | 부하 환경 전용 기준정보 사본을 만든다(원본은 안 바꿈). backend만 이 사본을 본다 |
| `recorder.py` | 기록용 구독자. 사건 msg_id와 브로커 `$SYS` 값을 남긴다 |
| `sampler.py` | 부하 DB의 상태 표·커밋 수를 1초마다 읽는다(`docker exec psql`) |
| `analyze.py` | 샘플로 지연 p50/p95/p99/최대, 지연 추세, 진짜 장비 갱신 간격, 커밋/s, msg_id 대조를 계산한다 |
| `ingest_log.py` | backend 로그의 요약 줄(`ingest_stats`)에서 단계 값(끝 줄 − 시작 줄)과 구간에 든 첫·마지막 줄 시각을 낸다(#11). 앱과 같은 칸 규칙(`bin_index`, `count_bins`)과 칸 백분위(`bin_percentile`)도 여기 있다(#13) |
| `compare_latency.py` | 눈금 맞추기 비교표. 단계마다 앱 히스토그램(`ingest_log.py` 결과)과 DB 방식(`analyze.py --ingest` 결과)을 나란히 놓고 판정 기준 1~4를 낸다(#13) |
| `measure_proc.ps1` | backend·FMS 프로세스와 DB·브로커 컨테이너의 CPU·메모리를 기록한다 |

## 복제 규칙

- ID: `LT<단위 3자리>-<원래 ID>` (예: `LT002-S2-EQ1`, `LT100-AGV-B01`). 단위 1은 진짜 공장이라 복제하지 않는다(2~999).
  첫 `-` 앞이 실제 셀·구역 이름이 아니다. FMS가 첫 `-` 앞을 셀로 읽기 때문이다(`FmsMqttHandler.zoneOf`).
- 복제 1단위 = 설비 21대(run2에서 status를 보낸 설비) + 라인 몫 7개(설비 status로 대신, `LT###-LS-<zone>`) + AGV 6대 + 사건 0.49건/s.
- 발행 규칙(interface.md): 설비·라인 몫 status는 QoS 1 + retained, AGV state는 QoS 0, 사건(`JUDGMENT`)은 QoS 1, retained 아님.
- 주기: 설비 1/0.97초, 라인 몫 1/0.96초, AGV 1/1.05초. 장비마다 시작 위상이 무작위다.
- 내용 변화: 설비 0.9%, 라인 몫 0.2%, AGV 9.6%(run2 측정 비율).
- 진짜 공장 판정을 바꾸지 않게: 설비는 RUN/IDLE만, `current_body_no`는 null, AGV 배터리 50~100, order 없음, 키트 이벤트 없음.
  기준정보 사본에서 복제 설비는 구역 `LT`(셀 아님), 복제 AGV는 `부품`이다(정지 권고는 차체 AGV만 본다).

## 실행

Python 3.11, `paho-mqtt==2.2.0`(재생기와 같음: `pip install -r tools/replay/requirements.txt`).

```bash
# 1) 기준정보 사본 (저장소 밖에)
python tools/loadtest/master_copy.py --scale 20 --out C:/study/ontrack-evidence/<날짜>-loadtest/master-data-x20

# 2) 브로커 없이 보낼 메시지 보기
python tools/loadtest/loadgen.py --scale 2 --dry-run 10

# 3) 기록·측정 시작 (각각 다른 터미널)
python tools/loadtest/recorder.py --port 1884 --out <결과>/x20
python tools/loadtest/sampler.py --container lt-db --db team3 --user team3 --out <결과>/x20 --seconds 660
powershell -File tools/loadtest/measure_proc.ps1 -Pids <backend>,<fms> -Containers lt-db,lt-mqtt -Out <결과>/x20 -Seconds 660

# 4) 부하 (10분). 목표를 못 냈으면 종료 코드 2, summary.json의 validity.valid = false
python tools/loadtest/loadgen.py --scale 20 --duration 600 --workers 4 --port 1884 --out <결과>/x20

# 5) 분석 (구간은 epoch 초)
python tools/loadtest/analyze.py <결과>/x20 --from <시작> --to <끝> --devices <결과>/x20/devices.csv

# 6) 요약 로그 단계 값 (형식: docs/measure/ingest-stats-log.md). window는 그 단계에서 고른 두 요약 줄의 시각
python tools/loadtest/ingest_log.py <backend 로그> --from <시작> --to <끝>

# 7) 눈금 맞추기(#13): 6)의 결과로 DB 지연을 앱과 같은 구간·경계로 세고, 둘을 나란히 놓는다
python tools/loadtest/ingest_log.py <backend 로그> --from <시작> --to <끝> > <결과>/x10/ingest.json
python tools/loadtest/analyze.py <결과> --ingest <결과>/x10/ingest.json --sampler-commits 3 --devices <결과>/x10/devices.csv > <결과>/x10/analyze-calib.json
python tools/loadtest/compare_latency.py --stage x10 <결과>/x10/ingest.json <결과>/x10/analyze-calib.json [--stage ...] [--json]
```

눈금 맞추기 측정 결과(2026-12-09, ×1·×10)는 [docs/measure/loadtest-calibration.md](../../docs/measure/loadtest-calibration.md).

`analyze.py`의 구간과 모집단.

| 선택지 | 구간 | 새로 더한 출력 |
| --- | --- | --- |
| `--from/--to` (기존) | `[from, to)`: 시작 시각 표본은 들고 끝 시각 표본은 빠진다 | `window_rule`, `latency_unfiltered` |
| `--ingest <ingest_log 결과>` | `(시작, 끝]`: 앱 요약 줄 두 개 사이와 같은 쪽. 시작 시각 표본은 빠지고 끝 시각 표본은 든다. `window`와 경계(`le_s`)를 그 파일에서 받는다. `--from/--to`와 같이 못 쓴다 | 위 둘 + `latency_bins`(칸별 수, 음수 수, 칸 백분위) |

- 복제 장비가 있으면 `--devices`(그 단계 devices.csv)나 `--all-devices`(거르지 않음, 앱과 같은 모집단)를 준다. 둘 다 없으면 멈춘다.
- `latency_all`·`latency_real`·`latency_replica`는 기존 뜻 그대로다. `latency_unfiltered`는 늘 거르지 않은 값이다.
- `--ingest` 경로에서도 `trend`, `real_max_gap`, `commit_per_s`는 기존처럼 `[from, to)`로 센다.
- `ingest_log.py`는 누적 값 감소와 `lat_le_s` 일치를 고른 구간 안의 줄에서만 본다. 그래서 한 로그 파일에 실행이 두 번 있어도 구간이 한 실행 안이면 계산하고, 구간이 재시작에 걸치면 멈춘다.

Windows Git Bash에서 `ingest_log.py`의 한글 오류 문구가 깨지면 `PYTHONIOENCODING=utf-8`을 앞에 붙인다(PowerShell에서는 확인하지 않았다).

`loadgen.py` 결과: `sent_per_second.csv`(초·종류별 건수, 예정 대비 가장 늦은 발행), `summary.json`(목표, 실제, 유효 여부, QoS 1 PUBACK 수), `events-w*.csv`(보낸 사건 msg_id), `devices.csv`.
유효 기준: 단계 평균이 목표의 98% 이상이고, 목표의 90% 미만인 초가 5% 이하(처음·마지막 초 제외).

## 시험

```bash
python -m unittest discover -s tools/loadtest -v
```

## 한계

- 지연은 그 단계에서 보내고 있는 장비만 센다(진짜 장비 + 그 단계 `devices.csv`). 앞 단계에서 멈춘 복제 장비는 뺀다.
- 지연은 `last_received_at − last_ts`라서 backend가 메시지를 처리하기 시작한 시각까지만 잰다. UPSERT·커밋 시간은 빠진다.
- 라인 7개 몫은 설비 status로 보낸다. 저장 비용(UPSERT 1회 + 커밋 1회)은 같지만, 설비는 상태가 바뀌면 이력 1행이 더 쌓인다.
- 복제 사건은 `equip_event_message` 1행만 쓴다. 진짜 사건(`fms/task`, `vehicle/event`)은 표를 더 많이 쓴다.
- 발생기·앱·DB·브로커가 PC 한 대에서 돈다. 화면(WebSocket 구독자)은 띄우지 않는다.
- 칸 넣기는 정수끼리 비교한다. DB 값은 마이크로초(psql `extract(epoch)`의 소수 6자리), 앱은 나노초(`Duration.toNanos`)다. DB 값은 ×1000 해서 나노초 경계와 비교한다. 그래서 경계와 1마이크로초 안으로 가까운 값은 두 방식에서 다른 칸에 들어갈 수 있다(DB 시각이 마이크로초로 반올림되는지 잘리는지는 확인 필요).
- DB 방식은 장비마다 2초 창의 마지막 값만 본다(`sampler.py --window`). 그래서 DB 표본은 앱 표본보다 적다.
- `ingest_log.py`는 누적 값이 줄어야 재시작으로 안다. 앱이 놀고 있어(값이 모두 0) 줄지 않으면 재시작에 걸친 구간을 못 알아챈다. 이때 `gaps`에 긴 간격이 보인다(PID로 실행을 나누는 개선은 #14).
