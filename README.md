# OnTrack

### AGV 운반 지연 사전 감지 및 대응 지원 관제 시스템

> 라인이 멈춘 뒤에 원인을 찾지 않고, 멈추기 전에 알려 준다.

가상 의장공장(기아 PV5 EVO Plant East 기준)의 설비·차량·AGV 상태를 한 화면에 모으고, AGV 운반이 늦어 메인 라인이 멈추기 전에 관제 요원에게 정지를 권고하는 모니터링 시스템입니다. 현대오토에버 모빌리티 SW스쿨 스마트팩토리 3조(5명)의 최종 프로젝트입니다(2026.11).

[![OnTrack 시연 영상 (3분 32초)](docs/media/demo-thumbnail.jpg)](docs/media/ontrack-demo.mp4)

**▶ [시연 영상 보기 (3분 32초)](docs/media/ontrack-demo.mp4)** · **[발표 슬라이드 (PDF, 37장)](docs/media/ontrack-final-presentation.pdf)**

시연 순서: 기준정보 등록 → 투입 계획 발행 → 위험 감지 → 관제 요원 호출 → 이력 조회

| 첫 경보 | AGV 교착 | 자동 시험 |
| :---: | :---: | :---: |
| **라인 정지 약 4.6분 전** | **0건** | **1,716개** |
| 리허설 정지 4번 모두 사전 경보 | AGV 36대, 117분 운행 | PR마다 실행 (백엔드 1,159 + FMS 557) |

<sub>숫자는 모두 리허설 run2에서 측정한 값입니다.</sub>

**목차**: [1. 문제](#1-문제-라인이-멈춘-뒤에야-원인을-찾는다) · [2. 전체 구조](#2-전체-구조) · [3. 현장 데이터 수집](#3-현장-데이터-수집) · [4. 핵심 로직](#4-핵심-로직-정지-여유-계산) · [5. AGV 운송 제어](#5-agv-운송-제어-fms) · [6. 관제 화면](#6-관제-화면) · [7. 결과](#7-결과) · [8. 트러블슈팅](#8-트러블슈팅) · [9. 다음 단계](#9-다음-단계) · [개발자 안내](#개발자-안내)

## 1. 문제: 라인이 멈춘 뒤에야 원인을 찾는다

의장 공장에서 설비는 설비 관제(SCADA)가, AGV는 AGV 관제(FMS)가 따로 봅니다. 각 시스템은 자기 영역만 보기 때문에, AGV가 늦었을 때 버퍼(BF)와 메인 라인이 언제 멈출지는 어느 쪽도 계산하지 않습니다.

그래서 라인이 멈춘 뒤에야 설비 → AGV → 배차 기록 순으로 화면을 옮겨 가며 원인을 찾습니다. OnTrack은 설비와 AGV 데이터를 합쳐 **라인 정지까지 남은 시간**을 계산하고, 멈추기 전에 원인과 조치를 알려 주는 것을 목표로 했습니다.

![As-is에서 To-be로: 개별 모니터링과 사후 대응에서, 정지 영향 계산과 사전 권고로](docs/media/slides/as-is-to-be.jpg)

## 2. 전체 구조

설비(PLC·인버터·시뮬레이터) → 설비 DAS(Node-RED) → MQTT → OnTrack(Spring Boot) → DB·WebSocket → Vue 3D 화면으로 이어집니다. AGV는 VDA 5050 규격으로 같은 MQTT 브로커에 붙습니다. 실물 PLC 1대, 인버터 1대, 3상 유도전동기 1대를 시뮬레이터와 함께 연결했습니다.

![시스템 아키텍처: 현장 설비부터 데이터 소스, 수집(DAS), 메시징, AGV 배차, 관제 서비스, 관제 화면까지](docs/media/slides/architecture.jpg)

## 3. 현장 데이터 수집

실제 공장과 같은 수집 경로(설비 → DAS → MQTT)를 그대로 따랐습니다. PLC는 MC 3E(이더넷), 인버터는 Modbus RTU(RS-485)를 게이트웨이로 Modbus TCP로 바꿔 읽고, DAS가 OPC UA로 표준화해 MQTT로 보냅니다. 그래서 현장에 도입할 때 설비를 바꾸지 않고 DAS 매핑만 고치면 연결됩니다.

![현장 설비 데이터 수집 계층: L0 센서부터 L3 MES까지](docs/media/slides/data-collection.jpg)

## 4. 핵심 로직: 정지 여유 계산

메인 컨베이어가 멈추기까지 남은 시간을 1초마다 계산합니다. BF가 꽉 차기까지 남은 시간에서 BF를 비우는 데 걸리는 시간을 뺀 값입니다.

$$\text{여유} = T_{full} - T_{clear}, \quad T_{full} = N_{empty} \times T_{takt} + t_{M5}, \quad T_{clear} = \max(t_{AGV},\ t_{cell})$$

- 여유가 택트(124초)보다 작으면 **주의**, 0초보다 작으면 **위험**으로 알립니다.
- $T_{clear}$를 정한 쪽(AGV 또는 셀)을 정지 위험의 원인으로 함께 보여 줍니다.
- 메시지를 받는 스레드(MQTT 콜백)와 판정 스레드(AlertWorker)를 나눴습니다. 상태가 바뀌면 판정 스레드에 다시 판정을 요청합니다.

![정지 여유 계산 흐름: MQTT 수신부터 판정, 경보 저장과 화면 전송까지](docs/media/slides/stop-margin-flow.jpg)

## 5. AGV 운송 제어 (FMS)

실제 공장은 AGV 업체의 FMS를 씁니다. 관제 기능을 시험하려고 현장 FMS의 동작을 직접 구현했습니다. FMS가 누가·어디로·어떤 길로 갈지 정해 AGV에 명령하면, OnTrack은 그 결과(도착 예상 시간, AGV 상태)로 라인 위험을 판단합니다.

- **배차·경로:** 가장 가까운 쉬는 AGV 배차, Dijkstra 최단 경로
- **교통:** 교차로 예약, 기다림 그래프로 교착 감지
- **예외:** 셀 고장 시 유연 셀(S4)로 변경, 빈 차 통신 끊김은 재배정, 차체를 실은 차는 옮기지 않고 관제 요원 호출
- **운영:** 충전(20% 이하 진입, 80% 이상 복귀), 키트 재고 공급, 셀 작업이 끝나기 전 다음 차 미리 보내기

![FMS 운송 제어: OnTrack, FMS, AGV의 역할과 배차·교통·예외·운영 기능](docs/media/slides/fms.jpg)

## 6. 관제 화면

3D 공장 화면에서 설비·차체·AGV의 위치와 상태를 실시간으로 봅니다. 경보는 원인과 해야 할 조치를 함께 띄웁니다.

![3D 관제 화면](docs/media/slides/screen-3d.jpg)

여유시간 분석 화면에서는 정지 위험 횟수, 가장 많은 원인, 시간대별 여유 그래프를 봅니다. 차체 번호로 공정 이력을 조회하고 CSV로 내려받을 수 있고, 로컬 LLM이 운영 보고서의 숫자를 읽어 검토용 해석 초안을 붙입니다.

![여유시간 분석 화면과 차체 이력](docs/media/slides/screen-margin.jpg)

## 7. 결과

![시연 결과: 첫 경보 시점, 자동 시험 수, 교착 건수](docs/media/demo-results.jpg)

데이터 수집, 운송 제어, 위험 예측, 관제는 목표를 모두 달성했습니다. 검증은 대형 부하 측정이 남아 95%로 평가했고, 이 부분은 프로젝트 이후 이어서 진행하고 있습니다([8장](#8-트러블슈팅)).

![목표 달성 총괄표](docs/media/slides/goals.jpg)

## 8. 트러블슈팅

발표 뒤 "운영 중에 생길 장애"를 직접 재현해 측정하고 고쳤습니다. 두 건 모두 판정 기준을 측정 전에 정하고, 고치기 전과 뒤를 같은 조건으로 쟀습니다.

### 8-1. DB가 멈추면 저장이 약 90초 동안 묶였다 (#32)

- **문제:** 저장 도중 DB가 응답을 멈추면, 저장 스레드가 약 90초 동안 돌아오지 않았습니다.
- **시도:** 시간 제한을 거는 후보 3가지를 같은 조건(쓰는 중 90초 멈춤, 각 3번)에서 비교했습니다.

  | 후보 | 멈춘 저장이 돌아온 시간 (3번) | 끊김 |
  | --- | --- | --- |
  | 고치기 전 | 90,075 / 90,055 / 90,044 ms | 아니오 |
  | `JdbcTemplate.queryTimeout` 5초 | 90,069 / 90,021 / 90,041 ms | 아니오 |
  | 저장 트랜잭션 timeout 5초 | 90,071 / 90,063 / 90,067 ms | 아니오 |
  | **DB 드라이버 `socketTimeout` 5초** | **5,062 / 5,046 / 5,066 ms** | **예** |

- **원인 (추정):** 앞의 두 방법은 서버에 "취소해 달라"고 부탁하는 방식이라, 서버가 멈추면 소용이 없습니다. `socketTimeout`은 클라이언트 쪽 소켓에서 기다림 자체를 끊습니다. 동작 방식은 드라이버 소스로 확인했고, 원인은 측정 결과에 맞춘 추정입니다.
- **결과:** 멈춘 저장이 **약 90초 → 약 5초**에 실패로 돌아옵니다. 정상 부하에서 저장 시간은 고치기 전과 "차이 없음"이었습니다(×1, ×10 부하, 각 9번의 중앙값 비교).
- 기록: [측정 결과](docs/measure/32-db-stall.md) · [정상 부하 재판정](docs/measure/32-load-recheck.md)

### 8-2. 이력이 쌓일수록 재시작 복구가 느려지다 실패했다 (#37)

- **문제:** 재시작할 때 복구에 필요한 것은 설비마다 최근 20건인데, 조회가 이력 전체를 읽고 정렬했습니다. 이력이 쌓일수록 시작이 느려졌고, 5,000만 행에서는 8-1에서 넣은 5초 제한에 걸려 복구가 3번 모두 실패했습니다.
- **개선:** 설비 이력 조회 2개는 인덱스에서 설비를 건너뛰며 설비마다 N건만 읽게, 키트 재고 조회는 창 함수와 정렬 대신 (설비, 키트)별 최신 시각을 집계해 조인하게 바꿨습니다. 옛 SQL과 결과가 같은지 무작위 데이터로 시험했습니다.
- **결과 (복구 전체, 3번의 중앙값):**

  | 이력 행 수 | 고치기 전 | 고친 뒤 |
  | --- | --- | --- |
  | 500만 | 10,120 ms | 259 ms |
  | 5,000만 | 347,078 ms | 4,673 ms |
  | 5,000만, 5초 제한 연결 | 실패 (0/3) | 3,652 ms (3/3) |

- **남은 것:** 키트 재고 조회는 아직 행 수를 따라 늘어납니다. 부분 인덱스를 넣으면 5,000만 행에서도 복구 전체가 약 20 ms인 것을 측정했고, 마이그레이션은 다음 PR에서 반영합니다.
- 기록: [측정 결과](docs/measure/37-restore-read.md)

### 팀 프로젝트 중 해결한 문제

- OnTrack을 재시작하면 MQTT 브로커 대기열이 주기 상태 메시지로 차서 배차 기록 77건이 빠졌습니다. 현재값은 QoS 0, 사건은 QoS 1로 나눠 구독하고 대기열 상한을 늘려, 재측정에서 101건이 모두 저장됐습니다.

## 9. 다음 단계

- 키트 재고 조회용 부분 인덱스 반영 (#37 두 번째 PR)
- 설비 수를 늘린 대형 부하 측정

---

## 개발자 안내

아래는 실행·테스트·저장소 구조 안내입니다. 처음이면 [`docs/GUIDE.md`](docs/GUIDE.md)부터 보세요.

### 무엇을 하나

| 기능 | 내용 | 자세히 |
| --- | --- | --- |
| 수집 | 설비(PLC·인버터·시뮬레이터) → 설비 DAS → MQTT → OnTrack. AGV는 VDA 5050으로 같은 브로커에 붙는다 | [interface.md](docs/design/interface.md), [설비 DAS 가이드](docs/guides/equipment-das.md) |
| 정지 권고 | BF가 차기까지 남은 시간과 비우는 데 걸리는 시간으로 정지 여유를 1초마다 계산. 주의(124초 미만)·위험(0초 미만) 2단계와 결정 원인 | [alerts.md](docs/api/alerts.md), [line-margins.md](docs/api/line-margins.md) |
| 운송 제어(FMS) | 배차·최단 경로·교차로 예약·셀 고장·통신 끊김 재배정·충전·키트 공급·2구간 선행 대기 | [fms/README.md](fms/README.md) |
| 관제 화면 | 3D 공장, 경보, 여유시간 분석, 이력, 투입 계획, 기준정보 관리 | [frontend/README.md](frontend/README.md) |
| 운영 보고서 | 서버가 집계한 숫자를 로컬 LLM이 읽고 검토용 해석 초안을 붙인다 | [report-frontend.md](docs/api/report-frontend.md) |

### 처음 오신 분

> Docker, CI, Spring Boot, Vue가 처음이면 **[docs/GUIDE.md](docs/GUIDE.md)** 부터 보세요. 실행법과 막힐 때 해결법이 있습니다.

- **먼저 읽을 것**
  1. [`AGENTS.md`](AGENTS.md): 사람과 AI가 같이 따르는 팀 규칙
  2. [`docs/design/interface.md`](docs/design/interface.md): 토픽·메시지·REST 약속
  3. [`docs/README.md`](docs/README.md): 문서 폴더 지도
  4. [`docs/sdd/T3-8-walking-skeleton/`](docs/sdd/T3-8-walking-skeleton/): 끝까지 한 번 도는 기준 구현의 계획(plan.md)과 결정 기록(decision.md, D-001~)
  5. [`docs/adr/README.md`](docs/adr/README.md): 기술 결정 목록
- **도구:** 할 일 Jira(T3), 회의록·회고 Confluence(SFaaS 3조 스페이스), 코드·설계 문서는 이 저장소

### 필요한 것

- JDK 21 (25는 안 됨, `docs/GUIDE.md` 8장), Node.js 24 (`.nvmrc`), Docker Desktop (Compose v2), Python 3.11 (시뮬레이터·재생기)

### 실행

#### 인프라

```bash
cp .env.example .env     # Windows: copy .env.example .env  (값은 비워 둬도 됨)
docker compose up -d     # DB(localhost:5433) + MQTT 브로커(localhost:1883) + Redis
```

#### 개발

```bash
cd backend && ./gradlew bootRun                      # API: http://localhost:8080/api/health  (Windows: gradlew.bat bootRun)
cd frontend && npm ci && VITE_API_MODE=server npm run dev   # 화면: http://localhost:5173
```

- 화면은 기본이 **가짜 데이터 모드**다. 실제 서버에 붙으려면 `VITE_API_MODE=server`를 준다(`frontend/src/api/mode.js`).
- 공장을 움직이려면 FMS와 시뮬레이터도 띄운다. 띄우는 순서: 인프라 → 백엔드 → 화면 → 투입 계획 업로드·발행 → FMS → AGV 시뮬레이터 → 생산 시뮬레이터.
  - FMS: [fms/README.md](fms/README.md) 2장
  - 시뮬레이터: [simulators/README.md](simulators/README.md)
  - 설비 DAS(Node-RED): [tools/das/README.md](tools/das/README.md)

#### 시연 (백엔드·화면을 Docker로)

```bash
docker compose --profile app up -d --build   # 화면: http://localhost:5173 (서버 모드로 빌드됨)
docker compose --profile app down            # 종료 (DB 데이터 유지)
```

### 테스트

```bash
cd backend && ./gradlew test                        # Testcontainers 시험은 Docker 필요
cd fms && ./gradlew test
cd frontend && npx vitest run && npx oxlint . && npx eslint .
cd simulators && python -m unittest discover -s . -v
python -m unittest discover -s tools/replay -v      # 저장소 루트에서
```

PR마다 GitHub Actions가 위 테스트와 Docker 빌드를 돌린다(`.github/workflows/ci.yml`). FMS·시뮬레이터는 해당 폴더가 바뀐 PR에서만 돈다.

### 구조

```
backend/     OnTrack 관제 서버 (Spring Boot 4.1, Java 21, JdbcTemplate, Flyway)
fms/         AGV 배차·교통 서버 (Spring Boot, VDA 5050)
frontend/    관제 화면 (Vue 3.5, Vite, three.js)
simulators/  생산·AGV 시뮬레이터 (Python)
tools/       설비 DAS Flow, 기준정보 변환, 재생기, 부하 측정 등
infra/       MQTT 브로커 설정
docs/        인터페이스 계약, ADR, API 명세, 기준정보, 계획·측정 문서
compose.yml  DB·브로커·Redis(기본) + backend·frontend(profile: app)
```

폴더마다 README가 있다. 처음 보는 폴더는 그 README부터 본다.

### 협업 규칙 요약

- `main`에 직접 push 하지 않습니다. 브랜치 → PR → 리뷰 1명 → squash merge.
- 할 일은 Jira(T3)에서 관리합니다. 브랜치·커밋·PR 제목에 이슈 키를 적습니다.
- PR 설명에 AI 사용 여부와 확인 방법을 적습니다(`.github/pull_request_template.md`).
- 자세한 규칙: `AGENTS.md`, 결정 기록: `docs/adr/`
