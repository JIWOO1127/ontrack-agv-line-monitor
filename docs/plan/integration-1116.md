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

## 2-A. main의 생산 시뮬레이터 + 정식 OPC UA/DAS 경로 (T3-18)

PR #31이 main에 병합된 뒤의 현재 실행 절차다. 이전 이 절의 직접 MQTT/배속 명령을 대체한다. 생산은 가상 설비 상태를 출력하고 FMS가 배차/목적지/재배정을 판단한다. 실물 PLC/인버터 상태로 가상 코어를 정지시키지 않는다.

```text
계획·FMS 픽업/배송 → 생산 시뮬레이터 → OPC UA → 설비 DAS → MQTT → OnTrack/FMS
FMS order/instantActions → AGV 시뮬레이터 → 개별 VDA MQTT state/connection
실물 PLC/인버터 → DAS → MQTT → OnTrack/FMS (가상 코어로 되먹임 없음)
```

### 실행 순서

1. 최신 main을 받고 ① 브로커, ② OnTrack, ③ FMS, ④ AGV를 준비한다. ⑤ 화면을 연다.
2. **⑦ 재생기와 ⑨ 수동 셀 작업은 실행하지 않는다.** 같은 토픽의 발행자가 겹치지 않도록 한다. 이전 실행의 retained 계획/설비 상태와 FMS 메모리 정리는 팀 시험 절차에 맞춰 함께 확인한다.
3. 저장소 루트에서 생산 OPC UA 서버를 실행한다.

```powershell
python -m venv .venv-opcua
.\.venv-opcua\Scripts\python.exe -m pip install -r simulators/requirements.txt -r simulators/requirements-opcua.txt
$env:PYTHONPATH = 'simulators'
.\.venv-opcua\Scripts\python.exe -B -m production --output opcua --host localhost --port 1883 --opcua-endpoint opc.tcp://127.0.0.1:4840/ontrack/
```

venv/설치가준비된 상태이면 설치는 생략한다. 서버 PC/컨테이너가 다르면 endpoint/broker 주소를 실제 환경으로 맞춘다. 정식 OPC UA는 **time-scale=1만 허용**한다. 기존의 옵션 없는 `--time-scale 20` 명령은 현재 기본 opcua 경로에서 오류가 나므로 사용하지 않는다.

4. PM의 설비 DAS를 연결한다. 실제 NodeId/타입/필드는 [출력 명세](../design/simulator-output.md)를 따른다. namespace URI로 index를 찾고 Snapshot 및 사건 RunId/LastSeq/Buffer를 수집한다. 개인 ontrack-test 토픽을 정식 Spring Boot 입력으로 혼용하지 않는다.
5. DAS가 계약 `ontrack/v1/equip/...`, `line/...`, `vehicle/event`로 정상 발행하는지 확인한 후 ⑥ 계획을 발행한다. 사건 버퍼/커서가 아직 미완성이면 전체 연동 통과로 기록하지 않는다.
6. BF 도착→FMS 배차→픽업·배송→셀 판정→검사·OUT을 확인한다. 계획/FMS 입력은 MQTT로 받고 생산 출력의 MQTT 발행자는 DAS 하나다.

### 물리 PLC 중복 발행 점검

- 정식 `--output opcua`와 `opcua_preview`는 **S1-PLC1/Q-CV1 상태 노드가 없고**, 생산 MQTT status도 직접 발행하지 않는다.
- S1-EQ1/EQ2 가상 Snapshot은 별개다. DAS의 실물 state/alarm + 가상 current_body_no 합치기와 단절 정책은 PM 담당이다.
- **기존 `--output mqtt` 시험 모드는 기준정보 전체 상태를 직접 발행하여 S1-PLC1/Q-CV1/충전기 가짜 IDLE도 포함할 수 있다.** 실물 DAS와 동시에 실행하지 않는다.
- 기존 ⑦ 재생기도 S1-PLC1 상태를 발행할 수 있다. 실물 시연에서는 위 실행 순서대로 재생기를 끄고, 과거 retained 상태/중복 생산 프로세스도 확인한다.
- 실물 PLC STOP인데 화면이 IDLE이면 먼저 `ontrack/v1/equip/S1-PLC1/status` 실제 수신값을 확인하고, S1-EQ1/EQ2도 함께 비교한다. 이 값이 STOP인데 화면이 IDLE인 경우와 MQTT부터 IDLE인 경우를 구분한다. 실제 발행자 확인 전 원인을 시뮬레이터로 단정하지 않는다.

### 계획 예정 시각 점검

현재 큐는 priority 내림차순 → planned_start(없음은 뒤) → seq 순으로 정렬한다. 맨 앞 항목이 미래 시각이면 등록을 기다리며 뒤 항목을 건너뛰지 않는다. **건너뛰기 도입은 계획 순서 정책 변경**이다. 시뮬레이터가 임의 재배정하는 방식으로 수정하지 않고 PM/계획 담당과 순서 의미를 합의한 뒤 별도 변경한다. 재현 시 plan_id/seq/priority/planned_start와 서버 시작 시각을 함께 기록한다.

### 가상 시나리오 옵션

| 장면 | 생산 명령에 추가 | 확인 |
| --- | --- | --- |
| 가상 S2 고장 | `--fault S2-EQ1@100+0` | S2 FAULT/상태가 DAS를 통해 FMS에 전달되는지 확인. 실제 재배정 결과는 FMS 공동 시험 |
| 가상 복구 | `--fault S2-EQ1@120+300` | 가상 고장 후 300초 뒤 복구 |
| 결품/보충 | `--enforce-stock --stock S2:KIT-S2=0 --supply S2:KIT-S2@600+2` | ARRIVE 뒤 START 대기, 재고 보충 후 시작 |
| NG 재작업 | `--ng-rate 0.3 --seed 7` | 같은 공정 START/END 반복, result/ng_code 보존 |

배속으로 개인 OPC UA 연결만 확인할 때는 별도 `production.opcua_preview`를 사용한다. 이는 가짜 AGV 경로이며 실제 FMS 연동 증거가 아니다. FMS/생산을 재시작해 시험할 때 차량 번호 0001 재사용과 FMS 기억 충돌을 확인한다.

### 확인 항목 (정식 OPC UA/DAS 조합)

| # | 성공 기준 | 결과 |
| --- | --- | --- |
| A1 | 계획 등록/STEP의 body_no/spec/plan_id/plan_seq가 DAS 경유 후 유지됨 | NOT_RUN |
| A2 | BF 도착 후 FMS 1구간 픽업/배송 결과로 지정 셀에 도착 | NOT_RUN |
| A3 | 셀 END OK 이후 FMS 2구간→Q1 배송 | NOT_RUN |
| A4 | Q1~Q3 및 OUT END까지 진행 | NOT_RUN |
| A5 | 설비/라인 상태 변경+1초, retained 정책, S1 실물 필드 합치기 정상 | NOT_RUN |
| A6 | 사건 누락/중복/배열 순서, 파일 컨텍스트·재접속/gap 확인 | NOT_RUN |
| A7 | 실물 PLC STOP이 MQTT 및 화면에서 STOP, 가짜 PLC 발행자 없음 | NOT_RUN |

기존 11/16의 MQTT 직접 발행+FMS 시험 결과를 현재 OPC UA/DAS 경로의 결과로 사용하지 않는다. 이번 정리는 문서 갱신이며 위 실제 공동 시험을 실행하지 않았다. 로컬 코어/소켓 결과는 [Stage3-2](T3-18-stage3-2.md)에서 구분한다.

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
