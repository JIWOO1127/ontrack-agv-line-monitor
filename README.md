# sfaas3-team3

SFaaS 3조 팀 프로젝트 **OnTrack** 저장소입니다. 가상 의장공장의 설비·차량·AGV 상태를 모아, AGV 운반이 늦어 메인 라인이 멈추기 전에 정지를 권고하는 모니터링 시스템입니다.

## 처음 오신 분
> Docker, CI, Spring Boot, Vue가 처음이면 **[docs/GUIDE.md](docs/GUIDE.md)** 부터 보세요. 폴더 지도, 실행법, 막힐 때 해결법이 있습니다.

- **기준 문서:** 인터페이스 계약 `docs/design/interface.md`, 기술 결정 `docs/adr/`, 작업별 계획·결정 `docs/sdd/`. 기능 명세서와 회의록은 Confluence(SFaaS 3조 스페이스).
- **먼저 읽을 것 (10분)**
  1. `AGENTS.md`: 사람과 AI가 같이 따르는 팀 규칙
  2. `docs/design/interface.md`: 토픽·메시지·REST 약속
  3. `docs/sdd/T3-8-walking-skeleton/`: 끝까지 한 번 도는 기준 구현의 계획(plan.md)과 결정(decision.md). T3-8 PR 머지 후 생김
  4. `docs/adr/0001-skeleton-stack.md`: 뼈대의 버전·도구 선택 이유
- **해 볼 것 (20분):** 아래 "실행"대로 띄워서 화면에 API·DB가 UP으로 보이는지 확인 → 안 되면 팀 채널에 화면 캡처
- **도구:** 할 일 Jira(T3), 회의록·회고 Confluence(SFaaS 3조 스페이스), 코드·설계 문서는 이 저장소

## 필요한 것
- JDK 21 (25는 안 됨, `docs/GUIDE.md` 8장), Node.js 24 (`.nvmrc`), Docker Desktop (Compose v2), Python 3.11 (재생기)

## 실행

### 개발 (추천)
```bash
cp .env.example .env              # Windows: copy .env.example .env  (값은 비워 둬도 됨)
docker compose up -d              # DB(localhost:5433) + MQTT 브로커(localhost:1883)

cd backend && ./gradlew bootRun   # API: http://localhost:8080/api/health  (Windows: gradlew.bat bootRun)
cd frontend && npm ci && npm run dev   # 화면: http://localhost:5173
```

### 시연 (전부 Docker)
```bash
docker compose --profile app up -d --build   # 화면: http://localhost:5173
docker compose --profile app down            # 종료 (DB 데이터 유지)
```

### 테스트
```bash
cd backend && ./gradlew test
cd frontend && npx vitest run && npx oxlint . && npx eslint .
```

## 구조
```
backend/    Spring Boot (Java 21)
frontend/   Vue 3 + Vite
docs/       ADR(docs/adr), 계획 파일(docs/plan)
compose.yml DB(기본) + backend·frontend(profile: app)
```

## 협업 규칙 요약
- `main`에 직접 push 하지 않습니다. 브랜치 → PR → 리뷰 1명 → squash merge.
- 할 일은 Jira(T3)에서 관리합니다. 브랜치·커밋에 이슈 키를 적습니다.
- 자세한 규칙: `AGENTS.md`, 결정 기록: `docs/adr/`
