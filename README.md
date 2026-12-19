# sfaas3-team3

SFaaS 3조 팀 프로젝트 **OnTrack** 저장소입니다. 가상 의장공장(기아 PV5 EVO Plant East 기준)의 설비·차량·AGV 상태를 한 화면에 모으고, AGV 운반이 늦어 메인 라인이 멈추기 전에 관제 요원에게 정지를 권고하는 모니터링 시스템입니다.

## 시연 영상

[![OnTrack 시연 영상 (3분 32초)](docs/media/demo-thumbnail.jpg)](docs/media/ontrack-demo.mp4)

이미지를 누르면 시연 영상(3분 32초, 720p)이 열립니다. 기준정보 등록 → 투입 계획 발행 → 위험 감지 → 관제 요원 호출 → 이력 조회 순서로 보여 줍니다.

- **발표 자료:** [최종 발표 슬라이드 (PDF, 37장)](docs/media/ontrack-final-presentation.pdf) — 배경, 시스템 구성, 정지 여유 계산, 트러블슈팅, 회고
- **과정:** 현대오토에버 모빌리티 SW스쿨 스마트팩토리 3조 최종 프로젝트 (2026.11)

![시연 결과: 사전 경보, 자동 시험 수, 교착 건수](docs/media/demo-results.jpg)

| 결과 | 값 | 측정 조건 |
| --- | --- | --- |
| 첫 경보 시점 | 라인 정지 약 4.6분 전 | 리허설에서 정지 4번 모두 사전 경보 |
| 자동 시험 | 1,716개 | PR마다 실행 (백엔드 1,159 + FMS 557) |
| AGV 교착 | 0건 | AGV 36대, 117분 운행 (리허설 run2) |

## 무엇을 하나

| 기능 | 내용 | 자세히 |
| --- | --- | --- |
| 수집 | 설비(PLC·인버터·시뮬레이터) → 설비 DAS → MQTT → OnTrack. AGV는 VDA 5050으로 같은 브로커에 붙는다 | [interface.md](docs/design/interface.md), [설비 DAS 가이드](docs/guides/equipment-das.md) |
| 정지 권고 | BF가 차기까지 남은 시간과 비우는 데 걸리는 시간으로 정지 여유를 1초마다 계산. 주의(124초 미만)·위험(0초 미만) 2단계와 결정 원인 | [alerts.md](docs/api/alerts.md), [line-margins.md](docs/api/line-margins.md) |
| 운송 제어(FMS) | 배차·최단 경로·교차로 예약·셀 고장·통신 끊김 재배정·충전·키트 공급·2구간 선행 대기 | [fms/README.md](fms/README.md) |
| 관제 화면 | 3D 공장, 경보, 여유시간 분석, 이력, 투입 계획, 기준정보 관리 | [frontend/README.md](frontend/README.md) |
| 운영 보고서 | 서버가 집계한 숫자를 로컬 LLM이 읽고 검토용 해석 초안을 붙인다 | [report-frontend.md](docs/api/report-frontend.md) |

## 처음 오신 분

> Docker, CI, Spring Boot, Vue가 처음이면 **[docs/GUIDE.md](docs/GUIDE.md)** 부터 보세요. 실행법과 막힐 때 해결법이 있습니다.

- **먼저 읽을 것**
  1. [`AGENTS.md`](AGENTS.md): 사람과 AI가 같이 따르는 팀 규칙
  2. [`docs/design/interface.md`](docs/design/interface.md): 토픽·메시지·REST 약속
  3. [`docs/README.md`](docs/README.md): 문서 폴더 지도
  4. [`docs/sdd/T3-8-walking-skeleton/`](docs/sdd/T3-8-walking-skeleton/): 끝까지 한 번 도는 기준 구현의 계획(plan.md)과 결정 기록(decision.md, D-001~)
  5. [`docs/adr/README.md`](docs/adr/README.md): 기술 결정 목록
- **도구:** 할 일 Jira(T3), 회의록·회고 Confluence(SFaaS 3조 스페이스), 코드·설계 문서는 이 저장소

## 필요한 것

- JDK 21 (25는 안 됨, `docs/GUIDE.md` 8장), Node.js 24 (`.nvmrc`), Docker Desktop (Compose v2), Python 3.11 (시뮬레이터·재생기)

## 실행

### 인프라

```bash
cp .env.example .env     # Windows: copy .env.example .env  (값은 비워 둬도 됨)
docker compose up -d     # DB(localhost:5433) + MQTT 브로커(localhost:1883) + Redis
```

### 개발

```bash
cd backend && ./gradlew bootRun                      # API: http://localhost:8080/api/health  (Windows: gradlew.bat bootRun)
cd frontend && npm ci && VITE_API_MODE=server npm run dev   # 화면: http://localhost:5173
```

- 화면은 기본이 **가짜 데이터 모드**다. 실제 서버에 붙으려면 `VITE_API_MODE=server`를 준다(`frontend/src/api/mode.js`).
- 공장을 움직이려면 FMS와 시뮬레이터도 띄운다. 띄우는 순서: 인프라 → 백엔드 → 화면 → 투입 계획 업로드·발행 → FMS → AGV 시뮬레이터 → 생산 시뮬레이터.
  - FMS: [fms/README.md](fms/README.md) 2장
  - 시뮬레이터: [simulators/README.md](simulators/README.md)
  - 설비 DAS(Node-RED): [tools/das/README.md](tools/das/README.md)

### 시연 (백엔드·화면을 Docker로)

```bash
docker compose --profile app up -d --build   # 화면: http://localhost:5173 (서버 모드로 빌드됨)
docker compose --profile app down            # 종료 (DB 데이터 유지)
```

## 테스트

```bash
cd backend && ./gradlew test                        # Testcontainers 시험은 Docker 필요
cd fms && ./gradlew test
cd frontend && npx vitest run && npx oxlint . && npx eslint .
cd simulators && python -m unittest discover -s . -v
python -m unittest discover -s tools/replay -v      # 저장소 루트에서
```

PR마다 GitHub Actions가 위 테스트와 Docker 빌드를 돌린다(`.github/workflows/ci.yml`). FMS·시뮬레이터는 해당 폴더가 바뀐 PR에서만 돈다.

## 구조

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

## 협업 규칙 요약

- `main`에 직접 push 하지 않습니다. 브랜치 → PR → 리뷰 1명 → squash merge.
- 할 일은 Jira(T3)에서 관리합니다. 브랜치·커밋·PR 제목에 이슈 키를 적습니다.
- PR 설명에 AI 사용 여부와 확인 방법을 적습니다(`.github/pull_request_template.md`).
- 자세한 규칙: `AGENTS.md`, 결정 기록: `docs/adr/`
