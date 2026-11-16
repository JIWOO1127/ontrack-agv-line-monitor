# 11/16 17:30 팀 통합 시험 실행 순서 (초안, T3-22)

- 목표: 계획 업로드·발행 → FMS 배차 → AGV 시뮬레이터 이동 → OnTrack 화면까지 한 번에 돌려 본다.
- 모두 **main 하나**에서 실행한다(V4 #29, 3D 화면 #20, AGV 시뮬레이터 #25가 머지됨).
- 이 문서의 명령은 **직접 실행해 보지 않았다.** 각 README에서 옮겼다. README에 없는 것은 "확인 필요"로 적었다.
- 시험이 끝나면 결과를 "확인 항목"의 결과 칸에 적고, 정리되면 이 파일은 지운다(AGENTS.md §13).

## 0. 미리 알아 둘 것

| 항목 | 지금 상태 | 시험에서 하는 일 |
| --- | --- | --- |
| 브로커 | 루트 `compose.yml`의 `mqtt`(호스트 1883) 하나만 쓴다 | `fms/compose.fms.yml`은 **쓰지 않는다**. 자기 브로커(1884)를 따로 띄우고 FMS를 거기에 묶어서 메시지가 갈라진다 |
| FMS를 1883에 붙이기 | `fms/README.md`: "이미 떠 있는 팀 브로커를 쓰려면 FMS만 실행하고 `FMS_MQTT_URL`을 그 브로커로 지정"(기본값이 `tcp://localhost:1883`). **FMS만 실행하는 명령은 없다** | **확인 필요(예림 님)**. 아래 ③은 가정 |
| 셀 작업 이벤트 | 생산 시뮬레이터 없음 | **사람이** `tools/replay/scenarios/manual/` 파일을 `--now`로 보낸다(⑨) |
| OnTrack의 FMS task 화면 | `/topic/tasks`를 아직 보내지 않음(`docs/api/tracking.md`) | task 상태는 mosquitto_sub로 본다 |
| 화면 실제 서버 모드 | `frontend/README.md`에는 안내가 없다. `src/api/mode.js`: `VITE_API_MODE=server`가 아니면 가짜 데이터 | ⑤에서 환경 변수를 넣고 실행 |

- 같은 토픽에 발행자는 하나다(계약 §2). 실제 설비 DAS(Node-RED)를 같이 켜면, DAS가 보내는 설비는 재생기에서 `--exclude-topic`으로 뺀다.
- `basic.jsonl`, `line-stop-risk.jsonl`은 AGV state가 들어 있어 시뮬레이터와 같이 쓰면 안 된다(`tools/replay/README.md`).

## 1. 준비 (한 번)

```powershell
git switch main; git pull
pip install -r tools/replay/requirements.txt   # 재생기 (paho-mqtt)
pip install -r simulators/requirements.txt     # AGV 시뮬레이터 (paho-mqtt==2.2.0)
cd frontend; npm ci; cd ..
```

- 성공: 셋 다 오류 없이 끝난다.
- 계획을 올릴 계정: **OPERATOR 계정**을 쓴다. ADMIN은 활성 세션이 1개라(`docs/api/auth.md`) 스크립트로 로그인하면 화면의 ADMIN 세션이 끊길 수 있다(가정: 같은 계정일 때).

## 2. 실행 순서

터미널을 여러 개 연다. 번호는 켜는 순서다. 명령은 저장소 루트 기준이다.

### ① DB + 브로커

```powershell
docker compose up -d
docker compose ps
```

- 성공: `db`가 `healthy`, `mqtt`가 `Up`.
- 메시지 보기 터미널 두 개를 따로 둔다:
  ```powershell
  # 전체
  docker compose exec mqtt mosquitto_sub -v -t "ontrack/#" -t "uagv/+/+/+/order"
  # FMS task만 (⑨에서 COMPLETED를 기다릴 때 본다)
  docker compose exec mqtt mosquitto_sub -v -t ontrack/v1/fms/task -t ontrack/v1/fms/assignment
  ```
  AGV state(`uagv/.../state`)는 6대가 1초마다 보내서 전체 창에서는 뺐다.

### ② 백엔드 (OnTrack)

```powershell
cd backend
.\gradlew.bat bootRun
```

- 처음 실행이라 ADMIN이 없으면, 같은 터미널에 `BOOTSTRAP_ADMIN_EMPLOYEE_NO`, `BOOTSTRAP_ADMIN_NAME`, `BOOTSTRAP_ADMIN_PASSWORD`를 환경 변수로 넣고 실행한다(`backend/README.md`). 값은 팀 `.env`에 있다. **이 문서에 적지 않는다.** bootRun은 `.env`를 자동으로 읽지 않는다.
- 성공: 로그에 오류가 없고, `http://localhost:8080/api/health`가 응답한다. Flyway가 V1~V4를 적용한다.

### ③ FMS — 확인 필요(예림 님)

```powershell
cd fms
$env:FMS_MQTT_URL = "tcp://localhost:1883"           # README 환경변수 표. 기본값도 이 값
$env:FMS_MASTER_DATA_DIR = "../docs/design/master-data"  # 기본값 master-data는 Docker용 경로
.\gradlew.bat bootRun                                 # (가정) README에 없음. Spring Boot 플러그인이 있어 될 것으로 봄
```

- 성공: 로그에 `FMS started: broker=… agvs=[…]`(README 기준).
- FMS는 계획·차량 연결을 메모리에만 둔다. 다시 시험하려면 FMS도 재시작한다.

### ④ AGV 시뮬레이터 (`simulators/agv/README.md`, 예림 님 확인)

```powershell
pip install -r simulators/requirements.txt
cd simulators
python -m agv --host localhost --port 1883
```

| 옵션 | 쓰는 때 |
| --- | --- |
| `--drop AGV-B02@30` | 통신 끊김 시험. 켠 뒤 30초에 AGV-B02의 통신을 끊는다 |
| `--disable AGV-B04` | 특정 AGV를 끈다 |

- 기본은 차체 4대 + 부품 2대, 처음 위치는 `home_station`의 노드(차체는 대기 장소 `D_WB`).
- 성공: 시뮬레이터 창에 오류가 없고, `docker compose exec mqtt mosquitto_sub -C 6 -v -t "uagv/+/+/+/state"`로 state가 보인다.
- CRITICAL까지 보고 싶으면 `--disable`을 두 번 써서(`--disable AGV-B03 --disable AGV-B04`) 차체 AGV를 2대만 켠다(3장 5번 참고). `--disable`은 여러 번 쓸 수 있다(`__main__.py`의 `action="append"`).

### ⑤ 화면 + 로그인

```powershell
cd frontend
$env:VITE_API_MODE = "server"
npm run dev
```

- `http://localhost:5173`을 연다(Vite 기본 포트). `/api`·`/ws`는 8080으로 넘어간다(`vite.config.js`).
- 성공: 머리글에 "가짜 데이터" 배지가 없다. 로그인된다. 3D에 AGV 6대가 대기 장소에 서 있다.

### ⑥ 계획 업로드·발행 (`docs/api/plans.md`)

계획 CSV: `tools/replay/scenarios/plan-261116-01.csv` (기준정보 `production_plan.json`과 같은 5행, 14대).

**기본: 성원 님 스크립트** (Git Bash)

```bash
export T3_IT_OPERATOR_NO=...         # OPERATOR 사번. 기록에 남기지 않는다
export T3_IT_OPERATOR_PASSWORD=...   # 기록에 남기지 않는다
OK_CSV=tools/replay/scenarios/plan-261116-01.csv PLAN_ID=PLAN-261116-01 \
  BASE_URL=http://localhost:8080 bash tools/plan-it/plan-it-http.sh
```

- 스크립트는 업로드 → 같은 파일 재업로드 → 틀린 CSV 업로드 → 목록 → 발행 → 재발행 → 없는 계획 발행 → 로그아웃을 차례로 부른다. 틀린 CSV(`PLAN-IT-261116-BAD`)는 저장되지 않는다.
- 성공: 출력의 `1-upload` 201, `5-release` 200, `6-release-again` 409. 메시지 보기 창에 `ontrack/v1/plan/released`가 한 번 보이고, 곧 `ontrack/v1/fms/task`에 `PLANNED` task가 나온다(셀 있는 차 13대 × 2건 + CHASSIS 1건 = 27건).
- 화면으로 해도 된다: `/plans`에서 같은 CSV 업로드 → [발행].

**예비: mosquitto_pub** (API가 안 될 때만)

```powershell
Get-Content tools\replay\scenarios\plan-released-261116-01.json -Raw |
  docker compose exec -T mqtt mosquitto_pub -r -q 1 -t ontrack/v1/plan/released -s
```

- 이 메시지는 `docs/design/plan-release.md` §4의 예시(실제 코드 출력)다. seq 5의 `planned_start`가 `null`인 것만 CSV와 다르다(FMS는 순서 정렬에만 씀).
- 이 길로 가면 OnTrack DB의 계획은 `RELEASED`가 아니다.
- 시험 뒤 지우기(retained): `docker compose exec mqtt mosquitto_pub -r -n -t ontrack/v1/plan/released`

### ⑦ 재생기

```powershell
python tools/replay/replay.py tools/replay/scenarios/integration.jsonl --hold 300
```

- AGV state는 보내지 않는다. 설비 23대·라인 IN~BF 상태와 차량 3대의 등록·M1~M5·BF 도착, BF 점유 증감만 보낸다.
- 실제 설비 DAS가 같이 돌면 그 설비를 뺀다. 예: `--exclude-topic ontrack/v1/equip/S1-PLC1/`
- `--hold 300`: ⑨를 다 보낼 때까지 상태를 계속 보낸다. 이 창은 끄지 않는다.
- 성공: 오류 없이 시각과 메시지가 찍힌다. 끝에 `끝. 메시지 N개를 보냈습니다`.

### ⑧ 정지 권고 보기 (재생 47~75초)

- 화면 경보 카드 또는 `GET /api/recommendations`. 3장 5번 기준.

### ⑨ 셀 작업 — 사람이 보낸다

**1구간 task `COMPLETED`를 FMS task 창(mosquitto_sub)에서 본 뒤** 그 차의 명령을 보낸다. 명령은 ⑦과 다른 터미널에서 실행한다.

| 차량 | 기다릴 메시지 (`ontrack/v1/fms/task`) | 그 뒤 명령 |
| --- | --- | --- |
| 0001 | `body_no` 0001, `to_station` `ST-S2-N`, `status` `COMPLETED` (재생 약 160초) | `python tools/replay/replay.py tools/replay/scenarios/manual/0001-S2.jsonl --now` |
| 0003 | `body_no` 0003, `to_station` `ST-S4-N`, `status` `COMPLETED` (재생 약 150초) | `python tools/replay/replay.py tools/replay/scenarios/manual/0003-S4.jsonl --now` |

- 0003의 `to_station`이 `ST-S2-N`이면 `manual/0003-S2.jsonl`을 보낸다(FMS가 고른 셀을 따른다).
- `--now`는 지금 시각 `ts`와 새 `msg_id`로 ARRIVE(0초) → START(1초) → END OK(6초)를 보낸다. client_id는 `replay-now-1`이라 ⑦ 재생(`replay-1`)을 끊지 않는다.
- BF 점유는 보내지 않는다. ⑦이 BF 상태를 1초마다 다시 보내서 손으로 보낸 값은 덮어써진다(`--now`가 거부한다).
- 성공: 곧 `ontrack/v1/fms/assignment`에 그 차의 2구간 배정, `uagv/.../order`가 보이고, AGV가 셀 → Q1로 움직인다.

## 3. 확인 항목

시각은 ⑦ 재생 시작 기준 **추정**이다(이동 시간 = `route_matrix` 빈 차 1.2 m/s, 실은 차 1.0 m/s + 시뮬레이터 정지 5초). 몇 초 어긋나는 것은 정상이다.

| # | 언제 | 볼 곳 | 성공 기준 | 결과 |
| --- | --- | --- | --- | --- |
| 1 | 3~40초 | 화면 차량 목록, `GET /api/vehicles` | 0001·0002·0003이 생기고 M1→M5로 공정이 넘어간다. `plan_id` = `PLAN-261116-01` | |
| 2 | 3~17초 | FMS task 창 | 등록마다 그 차의 task가 `vehicle_no`를 달고 다시 나온다(가정: FMS가 바뀐 task를 다시 발행). 0001·0003은 seq 1, 0002는 seq 5 | |
| 3 | 40초, 47초, 67초 | FMS task 창(`fms/assignment`), 전체 창(`order`) | BF 도착마다 배정 1건과 order 1건. 0001은 셀 S2, 0002는 Q1, 0003은 S4 | |
| 4 | 40초 이후 | 3D 화면 | 배정된 AGV가 `D_WB` → BF → 목적지로 움직인다. 싣는 동안 BF에 5초 선다 | |
| 5 | 47~75초 | 화면 경보 카드, `GET /api/recommendations` | `LINE_STOP_RISK` **WARNING**, 대상 BF, 여유 약 106초에서 줄어듦, 원인 `BODY_AGV_SHORTAGE`. 약 75초에 **CLEARED** | |
| 6 | 약 110초 | FMS task 창 | 0002(CHASSIS, BF→Q1) task `COMPLETED`, `eta_s` 0 | |
| 7 | 약 150~165초 | FMS task 창 | 0001(→S2), 0003(→S4) 1구간 task `COMPLETED` | |
| 8 | 7번 뒤 ⑨ | 화면 차량 상세, FMS task 창 | 차량 공정이 S2(S4) END OK로 바뀌고, 2구간(셀→Q1) 배정 → AGV 이동 → `COMPLETED` | |
| 9 | 끝까지 | 3D·설비 표 | 설비·라인이 통신 끊김으로 바뀌지 않는다(`--hold 300` 동안) | |

- 5번: WARNING은 AGV와 상관없이 뜬다(BF 2/2이면 여유가 항상 124초보다 작다). 시뮬레이터를 2대만 켜면 47초에 쉬는 차체 AGV가 없어 **CRITICAL**(`CANNOT_CLEAR`)이 뜬다. 이때 0003은 앞 AGV가 일을 끝낼 때까지(약 110초) BF에서 기다리므로, 90초 BF 감소가 실제보다 이르다.
- 3번의 0003 셀(S4)은 FMS `TaskBoard.reservedCells` 규칙에서 추정했다. FMS 결과가 우선이다.

## 4. 다시 할 때

1. 재생기·시뮬레이터·FMS를 멈춘다(Ctrl+C).
2. 예비 길(mosquitto_pub)을 썼으면 계획 retained를 지운다.
3. 같은 계획(`PLAN-261116-01`)은 다시 올리면 같은 파일이면 `duplicate`, 이미 발행했으면 409다(`docs/api/plans.md`). 같은 날 같은 차체 번호를 다시 쓰면 OnTrack 기록도 남는다. DB를 비우는 방법은 **팀이 정한다**(`docker compose down -v`는 사용자 계정까지 지운다).
4. ③부터 다시 켠다.

## 5. 남은 문제 (시험 전에 확인)

- [ ] FMS를 루트 브로커(1883)에 붙이는 실행 명령(③, `bootRun` 가정) — 예림 님
- [ ] 17:30 시험의 계획이 `PLAN-261116-01`인지. T3-11 통합 시험 문서(`docs/plan/T3-11-plan-it.md`)는 `PLAN-IT-261116-1730`(CHASSIS가 seq 2)을 쓴다. 그 계획으로 하면 `integration.jsonl`의 `plan_id`·`plan_seq`를 바꿔야 FMS가 차를 연결한다
- [ ] 실제 설비 DAS를 같이 켜는지, 켠다면 어느 설비 토픽을 보내는지(재생기에서 뺄 목록)
- [ ] 검사(Q1~Q3)·출고 STEP은 아무도 보내지 않는다. 오늘 범위 밖으로 둘지
