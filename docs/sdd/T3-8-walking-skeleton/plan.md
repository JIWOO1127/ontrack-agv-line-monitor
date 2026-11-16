# T3-8 걷는 해골: fixture 재생기 → MQTT → 수집·실적(M8) → DB → WebSocket → 화면

- Jira: T3-8
- 상태: 계획 합의됨 (2026-11-16 03:27, grill 인터뷰 3라운드) · 1단계 완료 (03:45) · 2단계 완료 (11/16) · 3단계 완료 (11/16, PR #16) · 4단계 완료 (11/16, PR 전)
- 결정 기록: [decision.md](decision.md)
- 관련 문서: `docs/design/interface.md`(인터페이스 계약, PR #5), 기능 명세서 v2(M8, B02~B05·B08·B10·B12·B13·C10)

## 1. Context

### 배경
- OnTrack은 의장공장의 설비·차량·AGV 상태를 모아, AGV 운반 지연으로 메인 라인이 멈추기 전에 권고하는 모니터링 시스템이다.
- 모듈 13개를 5명이 동시에 만든다. 끝까지 한 번 도는 기준 구현이 없으면 저녁 통합에서 처음으로 서로 연결해 보게 된다.
- 이 작업은 **가장 얇은 끝까지 한 줄**을 먼저 만든다. 앞단(생산 시뮬레이터·설비 DAS·AGV 시뮬레이터)은 재생기로 대신하고, 가운데의 수집·실적 모듈(M8)은 진짜로 만든다.
- 팀원이 이 PR을 보고 구조, 테스트, SDD 문서(plan.md·decision.md), AI 작업 순서를 따라 할 수 있게 한다.

### 외부 제약
- 일정: 11/16 저녁 통합 시험, 11/17 현업자 피드백, 11/20 기능 동결. 이 작업은 **11/16 정오**까지 1~3단계 머지가 목표다(D-016).
- AGENTS.md 규칙:
  - §5: 기능별 패키지, Controller → Service → Repository, 생성자 주입, 외부 연결은 인터페이스 뒤
  - §6: 대리키 + 자연키 `UNIQUE`, `ON CONFLICT`, `timestamptz`, 파라미터 바인딩
  - §9: 테스트 먼저, 정상 / 두 번 / 비었거나 범위 밖
  - §10: `build.gradle`·`package.json` 의존성, `compose.yml`, 마이그레이션은 사람이 확인 후 반영
- 메시지 형식은 인터페이스 계약 v0.1을 그대로 따른다. 바꾸려면 계약 문서부터 고친다.

### 기존 패턴 (골격, PR #7)
- 외부 연결을 인터페이스로 감싸고 테스트에서 람다로 가짜를 넣는다: `DbClock` / `JdbcDbClock` / `HealthControllerTest`.
- DB 접근은 `JdbcTemplate`(ADR-0002).
- 테스트 이름은 한국어 문장형(`DB가_응답하면_200과_UP`).
- 프론트 API 호출은 `frontend/src/api/`에만 둔다(AGENTS.md §8).
- 설정 값은 환경 변수, 기본값은 로컬 개발용(`application.yml`).

## 2. Scope

### 할 것
- 공유 fixture: `docs/design/fixtures/*.json` (인터페이스 계약 예시를 파일로)
- 재생기: `tools/replay/replay.py` + `scenarios/basic.jsonl`, M8이 받는 토픽 4종만(D-003, D-014)
  - `ontrack/v1/equip/{equip_id}/status`, `ontrack/v1/line/{zone_id}/status`, `ontrack/v1/vehicle/event`, `uagv/v2/ontrack/{agv_id}/state`
- M8 수집·실적 (`backend/.../tracking/`)
  - 받기: Paho MQTT 클라이언트를 `MessageSubscriber` 인터페이스 뒤에(D-004)
  - 검사: 필수 필드, 기준정보에 없는 ID, 미래 시각 5초 초과 거부(D-009), `msg_id` 중복 제거
  - 상태: 설비(가동·대기·정지·고장·통신 끊김 5초), 라인·BF, 차량 공정 진행·재작업, AGV
  - 순서 뒤바뀜은 거부하지 않고 기록 + "순서 이상" 표시(D-008)
  - 실적: 완료 대수, 재공, 가동률
  - 보낸 곳별 시계 차이 기록(D-013)
  - 저장: Flyway V2 테이블 7개(V1은 T3-6 users, D-040: `work_order`, `work_order_step`, `work_order_event`, `equipment_state`, `line_state`, `agv_state`, `equipment_event`), 건별 저장(D-012, D-041), 설비 이력은 상태가 바뀔 때만(D-011)
  - 재시작 시 DB의 마지막 상태로 복구
- WebSocket: 상태가 바뀌면 화면으로 전송(ADR-0008, STOMP)
- 화면: 골격 Vue 앱에 차량·설비·AGV 상태 표 한 페이지(D-007)
- compose: Mosquitto를 기본 서비스로 추가, 이미지 태그 고정(D-017)
- CI: 재생기 테스트 작업 추가 (1단계에서 추가)
- 인터페이스 계약: fixture를 만들다 찾은 어긋남 3개를 고침 (D-019~D-021, 1단계에서 추가)

### 하지 않을 것 (의도적 비범위)
- 3D 화면, 3D 목업 수정 (T3-12)
- 실제 생산 시뮬레이터·설비 DAS·AGV 시뮬레이터·FMS (T3-9, T3-10). 재생기로 대신한다.
- 경보 판단과 정지 권고 (M9, T3-11). M8은 상태 변경만 알린다.
- `plan/released`, `fms/task` 수신과 계획 진행률(B14)
- 로그인·권한 (T3-11의 M6). 이 화면은 권한 없이 본다.
- 묶음 저장, AGV 위치 이력, 거부 메시지 저장 표
- 기준정보 업로드 화면. 이번에는 시험용 기준정보 ID 목록(설비·구역·AGV)을 설정 파일로 둔다.

## 3. Plan

| 단계 | 목표 | 완료 기준 | 상태 |
| --- | --- | --- | --- |
| 0 | 계획·결정 문서 | plan.md·decision.md 합의, 커밋 | 완료 (11/16 03:27) |
| 1 | fixture와 재생기 | 재생기 실행 시 `mosquitto_sub`에서 4종 토픽이 보인다 | 완료 (11/16 03:45) |
| 2 | M8 핵심 로직 (순수 Java) | 단위 테스트 U1~U12, 계약 테스트 통과 | 완료 (11/16) |
| 3 | MQTT 연결 + Flyway + 저장소 | Testcontainers 통합 테스트 I1~I3 통과 | 완료 (11/16, CI 확인 전) |
| 4 | WebSocket + 조회 API + 상태 표 화면 | 재생기를 돌리면 표가 바뀐다 (시나리오 체크리스트) | 완료 (11/16, 화면 눈 확인 전) |
| 5 | 문서 정리와 PR | plan·decision 최신, 테스트 결과를 PR에 첨부 | 대기 |

- 각 단계는 "실패하는 테스트 → 최소 구현 → 정리 → 커밋" 순서로 한다.

### 진행 기록
- **11/16 03:45 1단계 완료**
  - 만든 것: fixture 5종(`docs/design/fixtures/`), 재생기(`tools/replay/`), basic 시나리오 191줄, compose `mqtt` 서비스, CI `replay` 작업
  - 재생기 테스트 26개 통과 (Python 3.11.18, 3.13.18). 테스트를 먼저 쓰고 실패를 확인한 뒤 구현했다.
  - 실제 브로커 확인: 저장소의 `infra/mosquitto/mosquitto.conf`로 Mosquitto 2.0.18을 띄우고 basic을 끝까지 재생(134초) → `mosquitto_sub`가 2,647건을 모두 받음
    - 토픽 4종: `equip/*/status` 803건, `line/*/status` 945건, `uagv/*/state` 803건, `vehicle/event` 96건
    - 같은 `msg_id` 2번 1건, 출고 3대, NG 1건(S4, NG01)
    - Q1-EQ1·AGV-P02 신호 최대 간격 8초 (통신 끊김 판정 5초 초과)
    - AGV `headerId` 0→127로 1씩 증가
    - Docker 이미지(`eclipse-mosquitto:2.0.22`) 자체는 작업 환경에 Docker가 없어 띄워 보지 못했다. 팀 PC에서 `docker compose up -d`로 확인 필요
  - 구현 중 결정 D-018~D-021 추가 (서지우 확인 전). 인터페이스 계약 예시 3곳을 기준정보에 맞춤
- **11/16 2단계 완료**
  - 만든 것: `backend/.../tracking/` 순수 Java (Spring·MQTT·DB 없음). 입구 `TrackingService.handle(토픽, JSON)`, 통신 끊김 `checkCommLost()`
  - 테스트 43개 통과 (`tracking` 패키지, JUnit 5, `MutableClock`으로 시간 고정). U1~U12는 실패를 먼저 확인한 뒤 구현. 계약 테스트는 앞 단계에서 record가 이미 생겨 처음부터 통과
  - JSON은 web 스타터의 Jackson 3.1.7 사용, `build.gradle` 변경 없음
  - U1 "공정 12단계"는 등록 1 + CARGO 공정 11개로 해석 (가정)
  - 결정 D-022~D-028 추가. D-024(가동률)는 서지우 선택, 나머지는 확인 전
- **11/16 리뷰 반영**
  - main(PR #8 문서 정합성, PR #9 기준정보 JSON) 위로 rebase, 충돌 없음
  - A1 AGV 중복 키 + `timestamp`(D-029), A2 회차는 END 뒤에만(D-030), A3 공정 seq 순서 List + IN(D-031), A4 라인 통신 끊김 + 판정 시간 기준정보 값(D-032), A5 테스트 기준정보 = 기준정보 JSON, Q-CV1(D-033)
  - B 재생기 basic에 검사 라인 대기 장면(D-034)
  - C 검사 라인 대기 정지 권고는 M9(D-035), 인버터 쓰기는 MQTT 아님(D-036)
  - D 차량 표 이름 `work_order`·`work_order_step`·`work_order_event`(D-037), `tracking` 계층 폴더(D-038)
- **11/16 3단계 완료** (브랜치 `feat/T3-8-step3-mqtt-db`, 1~2단계는 PR #13으로 머지됨)
  - 만든 것: 마이그레이션 V1(T3-6 users 옮김)·V2(M8 표 7개), `JdbcTrackingRepository`(ON CONFLICT), `MasterDataProvider` + JSON 임시 구현, `MessageSubscriber` + Paho 구현, `TrackingRunner`(복구 → 구독 → 1초 판정), `TrackingListener`(4단계·M9 알림 통로)
  - 테스트(로컬 Docker로 실행): 백엔드 229개 중 실패 0, 건너뜀 11(T3-6 `UserPostgresIntegrationTest`, `T3_IT_DB_URL` 필요 → 일회용 DB로 따로 돌려 11개 통과). 새 테스트 17개(Testcontainers 15개 + 기준정보 2개) 건너뜀 없이 통과. 재생기 27개 통과
  - 실패 먼저 확인: 기준정보·저장소·복구·구독 테스트는 컴파일 실패(없는 클래스)로 확인. 기준정보 테스트는 구현 첫 실행에서 실제로 실패했다(`CHASSIS` 셀 "없음"). Mosquitto 끝까지 테스트는 구현 뒤에 써서 처음부터 통과
  - 실제 앱 확인: `bootRun` + Mosquitto 2.0.22 + 재생기 basic 2,782건 → 출고 3대, NG 재작업 1대, 미래 시각 거부 1건, 저장 오류 0. 재시작하면 같은 상태로 복구(D-046, D-043)
  - Flyway가 들어가며 T3-6 API 테스트 81개가 깨져, 테스트 기본값에서 Flyway·M8을 껐다(D-045)
  - main(PR #15, T3-6) 위로 rebase, `build.gradle` 충돌 없음
  - 결정 D-039~D-047 추가
  - PR #16(Draft) CI 4개 통과 뒤 리뷰 반영: V1 옛 주석 정리, V2 주석 사실대로, compose `backend`에 `MQTT_URL`·`ONTRACK_SERVER_NO`·기준정보 폴더(읽기 전용 볼륨), CI에서는 Testcontainers를 건너뛰지 않음(D-048). 백엔드 232개 중 실패 0, 건너뜀 11(T3-6 `UserPostgresIntegrationTest`)
- 4단계(WebSocket + 상태 표 화면)는 다음 PR로 나눈다(D-016). `TrackingListener` 빈을 더해 `TrackingChange`를 STOMP로 보낸다.
  - M9(정지 권고 2종)는 서지우가 이어서 맡음(11/16)
- **11/16 4단계 완료** (브랜치 `feat/T3-8-step4-websocket`, PR #16 머지 전이라 3단계 브랜치 위에서 시작. #16이 머지되면 main 위로 rebase)
  - 범위: M11(실시간 전송)과 M12 중 설비·구역·차량·AGV 조회. 계획·사용자·감사 로그 API는 조성원 님 몫이라 만들지 않음. M9는 이 PR에 없음
  - refactor(먼저, 따로 커밋): 현재 상태·중복 확인·실시간 전송을 인터페이스 뒤로, 지금은 메모리(D-049). 기존 테스트 240개 그대로 통과
  - 만든 것: 조회 REST 7개(`docs/api/tracking.md`, 구현 전에 먼저 커밋·push), `/ws` STOMP 채널 4개(+ tasks·alerts 이름만), AGV 초당 2번(D-051), 화면 SEND 차단(D-052), 상태 표 화면(D-053), 목록은 기준정보 전부(D-054)
  - 의존성: `spring-boot-starter-websocket`, `@stomp/stompjs` ^7.5.0 (서지우 승인, D-050). `SecurityConfig` 변경 없음
  - 테스트 (11/16, 이 PC, Docker 29.9.2)
    - 백엔드 `gradlew test --rerun`: 267개 중 실패 0, 건너뜀 11(T3-6 `UserPostgresIntegrationTest`, `T3_IT_DB_URL` 필요). 새 테스트 27개(REST 12, WebSocket 4, 끝까지 1, 스로틀 5, 리스너 5) + refactor 8개
    - 프론트 `npm ci && npx vitest run`: 14개 통과(새 11개)
    - 재생기 `python -m unittest discover -s tools/replay -v`: 27개 통과(Python 3.11.9, paho-mqtt 2.2.0을 깐 가상 환경. 이 PC 기본 Python에는 paho가 없음)
    - 실패 먼저 확인: 백엔드·프론트 새 테스트는 구현 전에 컴파일 실패·import 실패로 확인. 보안 테스트는 SEND 차단을 뺀 코드로 돌려 실패하는 것도 확인
  - 직접 확인 (11/16 12:32~12:40): 일회용 PostgreSQL 17(55432) + `eclipse-mosquitto:2.0.22`(11883) + `gradlew bootRun` + `replay.py basic`(2,782건, 134초). 화면 대신 STOMP 기록기(Python, 로그인 쿠키로 `/ws` 구독 4채널)로 175초 동안 받은 2,802건과 REST로 확인했다
    - [x] 정상 완료 2대: `PV5-261116-0001` CARGO, `0002` CHASSIS → `DONE`, `OUT END`
    - [x] NG 재작업 1대: `0003` S4 1회차 NG(NG01) → 2회차 OK, `rework_count` 1, `DONE`
    - [x] 설비 고장·복구: `S2-EQ2` 70초 FAULT(`CELL_FAULT`) → 82초 IDLE
    - [x] 중복 무시: 차량 메시지 96건 중 `/topic/vehicles` 95건(같은 msg_id 1건 안 나감)
    - [x] 순서 이상 표시: `0002` Q2 기록 `out_of_order` true, 차량 `out_of_order` true
    - [x] 5초 끊김: `Q1-EQ1` 102초부터 7초 무음 → 107초 COMM_LOST → 109초 복귀. `AGV-P02` 108초부터 7초 무음 → 113초 끊김 → 115초 복귀. 재생이 끝난 뒤 설비 7대·라인 7개·AGV 6대 모두 끊김
    - [x] 미래 시각 거부: `S2-EQ1` 6초 미래 1건 거부(서버 로그), 그 상태는 화면에 안 나감
    - [x] Q-CV1 정지·재가동: 101초 STOP → 112초 RUN
    - [x] AGV 초당 2번: AGV마다 1초 창 최대 2건(재생기가 초당 1번만 보내서 제한이 실제로 걸리지는 않음, 자동 테스트로 확인)
    - [x] 목록은 기준정보 전부: 설비 23(받은 7, 받은 적 없음 16), 구역 7, AGV 6
    - [x] 재시작 복구: "M8 복구: 설비 7, 라인 7, AGV 6, 차량 이벤트 95", 복구 후 REST 값이 같음
    - [x] Vite 프록시(5173)로 REST·`/ws` 연결 성공, `Origin: http://evil.example`은 403
    - [ ] **화면(브라우저) 눈 확인은 실행하지 못함**: 이 작업 환경에 브라우저 도구가 없다. 화면 코드는 vitest 3개(로그인 칸, REST로 채움, WS 0.5초 반영)와 `vite build`로만 확인
  - 확인 중 찾은 것: 재시작 직후 retained 상태가 다시 와서 끊김이던 설비가 판정 시간 동안 옛 상태로 돌아간다(이력에 COMM_LOST → IDLE → COMM_LOST, D-043 "확인 필요"와 같음). 메인 라인은 재생기가 `occupied` 0/0을 보내 null이 아니라 0으로 보인다(문서 고침)
  - 결정 D-049~D-054 추가
- **11/16 PR #19 CI 복구** (main #18·#22 합친 뒤): `MasterDataProvider` @Primary 빈 중복으로 16개 실패 → 임시 JSON 빈·테스트 @Primary 삭제(D-055). 로컬 351개 중 실패 0, 건너뜀 23
- 정오까지 4단계에 못 가면 1~3단계만 먼저 PR, 4단계는 다음 PR로 나눈다(D-016).
- **11/16 M9(경보·정지 권고) 1차** (Jira T3-19, 브랜치 `feat/T3-19-m9-alerts`, PR #19 위. #19 머지 뒤 main 위로 rebase)
  - 범위: 메인 라인 정지 권고(LINE_STOP_RISK, S09), 기본 경보(EQUIP_FAULT·COMM_LOST·LINE_BLOCKED·INV_TRIP, B07·B15), 저장(V3)·REST·`/topic/alerts`, 상태 표 한 줄. 검사 라인 대기 권고(S17)는 자리만(기준값 11/17)
  - 순서: `docs/api/alerts.md` 먼저 push(성재원 님 PR #20 `mappers.js`가 이것을 따른다) → 계산 → 저장·API → 화면 → 테스트 → 문서
  - PR #19 CI 복구가 먼저였다(D-055). M9 브랜치는 그 위로 rebase하고 결정 번호를 D-056부터로 옮겼다
  - 테스트 (11/16, 이 PC, Docker 사용)
    - 백엔드 `gradlew test --rerun`: 416개 중 실패 0, 건너뜀 23(T3-6·T3-11 PostgreSQL 테스트, `T3_IT_DB_URL` 필요). 경보 테스트 65개(계산 34, 서비스 12, 판정 스레드 3, 알림 통로 2, 기준정보 4, PostgreSQL 저장소 4, REST 5, 끝까지 WebSocket 1)
    - 기존 테스트 1개 고침: `TrackingSubscriptionTest`의 Flyway 버전 기대값 `["1","2"]` → `["1","2","3"]`(V3가 생김, 약하게 바꾼 것 아님)
    - 프론트 `npx vitest run`: 17개 통과(새 3개)
    - **TDD 순서:** 계산 클래스는 구현을 먼저 썼다(어김). 저장소·서비스·REST·화면은 실패 먼저 확인(컴파일 오류 46개 = 없는 클래스 9개, vitest 실패 3개)
  - 끝까지: `AlertRealtimeTest`(실제 포트, 로그인 STOMP): M5 작업 중 + BF 2/2 + 차체 AGV 신호 없음 → 1초 판정 → `/topic/alerts`로 CRITICAL, `margin_s` null, 원인 BODY_AGV_SHORTAGE
  - **직접 확인(재생기 + 실제 앱 + 화면): 실행하지 못함.** 재생기 basic에는 "BF 2칸 + AGV 없음" 장면이 없다(Backlog) → 11/16 오후 장면을 만들어 직접 확인함(아래)
  - CI: 이 작업 환경에 `gh`가 없어 결과를 보지 못했다(확인 필요)
  - 결정 D-055(4단계 CI), D-056~D-061(M9)
- **11/16 M9 main 위로 옮김, 정지 권고 장면, margin_state**
  - PR #19가 main에 squash 머지됨 → `git rebase --onto origin/main 874a18e`로 M9 커밋 6개만 옮김. 충돌 없음, 파일 내용은 옮기기 전과 같음(`git diff` 없음)
  - 정지 권고 장면 `docs/design/fixtures/line-stop-risk.jsonl` + 백엔드 `LineStopRiskScenarioTest`(가짜 시계로 같은 파일 재생) + 재생기 형식 검사 6개 (D-063)
  - `margin_state`(NUMBER·CANNOT_CLEAR·NO_RISK) 추가, CANNOT_CLEAR → NO_RISK도 갱신·전송, 상태 표 문구 (D-062)
  - 테스트 (11/16, 이 PC, Docker 사용): 백엔드 `gradlew test --rerun` 423개 중 실패 0, 건너뜀 23(같은 PostgreSQL 테스트) / 프론트 `npx vitest run` 20개 통과 / 재생기 `python -m unittest discover -s tools/replay` 33개 통과
  - **직접 확인 (11/16 14:25~14:30):** `docker compose up -d`(db·mqtt, 빈 DB) + `gradlew bootRun`(V1~V3 적용, 임시 관리자 계정은 환경 변수로만) + `replay.py line-stop-risk.jsonl`(430건, 70초). `GET /api/recommendations`를 0.5초마다 불러 기록. 시각은 재생 시작 기준(감시 시작과 약 1.5초 차이를 뺀 값, 약간 어긋날 수 있음)
    - [x] 10.2초 WARNING 열림, 여유 23 (표 24: 판정이 0.x초 늦어 내림)
    - [x] 34.1초 CRITICAL, 여유 −1
    - [x] 40.2초 WARNING으로 내려감, 여유 69
    - [x] 45.3초 여유 188(154 이상), 50.3초 107로 떨어짐, 52.4초 181로 다시 오름
    - [x] 63.1초 CLEARED (52초 + 10초. 55초에는 해제되지 않음)
    - [ ] **상태 표 화면 눈 확인: 실행하지 못함.** 프론트·브라우저를 띄우지 않았다. 문구는 vitest로만 확인
    - 이 확인은 `margin_state`를 넣기 전 코드로 했다. `margin_state` 뒤로는 자동 테스트만 돌렸다
- **11/16 AGV 쉬는 상태 판정 (D-064)**
  - 상태 표 화면 확인은 하지 않기로 함(성재원 님 PR #20이 `StatusBoard.vue`를 지우고 관제 화면이 대체)
  - 작업 중 = `nodeStates`·`edgeStates` 남음 / 주행 중 / 짐. `orderId`는 보지 않음. M8에 남은 노드·엣지 수 추가(DB 저장 안 함)
  - 장면 AGV state에 `nodeStates`·`edgeStates` 추가, 끝낸 AGV에 `orderId`를 남김 → 장면 결과 그대로
  - 직접 확인(실제 앱)은 이번 변경 뒤에 다시 하지 않았다 → 아래 D-065 직접 확인에서 함께 확인
- **11/16 재시작 직후 잘못된 권고 막기 (D-065)**: V4는 만들지 않음(번호 겹침). 복구 뒤 차체 AGV state를 한 번씩 받을 때까지(최대 5초) 정지 권고 판정 안 함. nodeStates 없는 state는 받고 개수·로그
  - 테스트 (11/16, 이 PC, Docker): 백엔드 439개 중 실패 0, 건너뜀 23 / vitest 20 / 재생기 35
  - **직접 확인 (11/16 15:00~15:07):** 일회용 PostgreSQL 17(55432, 끝나고 삭제) + compose mqtt + `bootRun`. compose DB는 그대로 둠(임시 관리자 90000001 유지, 같은 날 0901 기록과도 안 겹치게)
    - [x] 장면 재생(`margin_state`·D-064·D-065 코드): 10.8초 WARNING(23) → 34.7초 CRITICAL(−1) → 40.8초 WARNING(69) → 45.9초 188 → 51.0초 107 → 53.0초 181 → 63.7초 CLEARED. 시각은 감시 시작과의 차이(약 1.5초)를 뺀 대략 값
    - [x] 앱을 먼저 띄우고 재생을 나중에 하면 "5초 동안 안 온 AGV 4대를 기다리지 않고 판정 시작" 로그
    - [x] 재시작(재생 계속 중): 복구 1초 뒤 "모두 받아 판정 시작", 30초 동안 정지 권고 없음(재시작 전 B01은 끝낸 orderId가 남은 채 쉬는 AGV로 셈)
    - [x] 재시작(재생 멈춤 → 3.5초 뒤 AGV state만 재생): 복구된 WARNING(114)이 AGV state가 없던 약 5초 동안 그대로(CRITICAL·CANNOT_CLEAR로 안 오름) → "모두 받아 판정 시작" → WARNING 106(NUMBER)
    - 재시작 확인 장면은 scratchpad 임시 파일(커밋 안 함): M5 차 + BF 1/2 + 대기 장소의 쉬는 B01

## 4. Verification

### 재생기 테스트 (1단계, Python unittest, 브로커 없이 가짜 시계)
- fixture마다 계약 필드가 모두 있음, AGV state는 VDA 5050 2.1.0 필수 필드가 모두 있음
- 보낼 때마다 새 `msg_id`·보낸 시각, `ts_shift`, `resend`(같은 `msg_id`), 상태 토픽 1초 재전송과 retained, `mute`, AGV `headerId` 증가
- 시나리오 오류는 줄 번호와 함께 거부 (없는 fixture, 없는 필드, 시각 역순 등)
- basic 시나리오가 아래 "시나리오" 체크리스트의 상황을 모두 담고 있음

### 단위 테스트 (JUnit, `Clock` 고정, fixture 사용)

| # | 상황 | 기대 결과 |
| --- | --- | --- |
| U1 | 차량 등록 → 공정 12단계 → 완료 | 완료 처리, 재공 수가 맞음 |
| U2 | 같은 `msg_id` 두 번 | 한 번만 반영 |
| U3 | END가 START보다 먼저 옴 | 거부하지 않고 기록, "순서 이상" 표시 |
| U4 | NG 판정 후 같은 공정 재작업 | 재작업 표시, 2회차로 기록 |
| U5 | 없는 설비 ID, 필수 필드 없음 | 거부, 거부 수 증가 |
| U6 | 미래 시각 4초 / 6초 | 4초는 받고 6초는 거부 |
| U7 | 설비 신호 5초 없음 → 다시 옴 | 통신 끊김 → 복구 |
| U8 | 같은 RUN이 계속 옴 | 이력은 상태가 바뀔 때만 생김 |
| U9 | 가동 30분, 고장 10분 | 가동률 75% |
| U10 | 보낸 곳별 시계 차이 | 받은 시각 − `ts`가 기록됨 |
| U11 | BF 점유 변경, 라인 막힘 | 라인 상태 갱신 |
| U12 | AGV 상태, AGV 5초 무신호 | 위치·배터리 갱신, 통신 끊김 |

### 계약 테스트
- fixture 파일마다 모든 필드가 빠짐없이 도메인 객체로 읽힌다.

### 통합 테스트 (Testcontainers, 실제 PostgreSQL)

| # | 상황 | 기대 결과 |
| --- | --- | --- |
| I1 | 같은 메시지를 두 번 저장 | DB에 1줄 |
| I2 | `timestamptz` 저장 후 조회 | 시간대까지 같은 시각 |
| I3 | 서비스를 다시 만듦 | DB의 마지막 상태로 복구 |

### 시나리오 (직접 확인)
- 재생기 `basic` 시나리오 실행 후 화면 표에서 확인: 정상 완료 2대, NG 재작업 1대, 설비 고장·복구, 중복 메시지 무시, 순서 이상 표시, 5초 끊김, 미래 시각 거부.
- 결과는 PR에 체크리스트로 남긴다.

### 실행 명령
- 백엔드: `cd backend && ./gradlew test`
- 프론트: `cd frontend && npx vitest run`
- 재생기: `python tools/replay/replay.py tools/replay/scenarios/basic.jsonl`
- 재생기 테스트: `python -m unittest discover -s tools/replay -v`

## 5. 실행 전제
- PR #7(골격)이 머지돼 있다. 늦어지면 그 브랜치 위에서 시작하고 머지 후 main 기준으로 다시 올린다(D-002).
- 의존성 추가가 승인된다: Paho MQTT, Flyway, Testcontainers, Spring WebSocket. PR 설명에 이유를 적는다.
- 테스트를 돌리는 PC와 CI에서 Docker를 쓸 수 있다.
- 통합 시험 전 모든 PC(노트북 1~5, 미니 PC)를 같은 NTP 서버에 동기화하고, `w32tm /stripchart`로 차이가 1초 안쪽인지 확인해 기록한다. 노트북 절전은 끈다.
- 메시지 형식은 인터페이스 계약 v0.1(PR #5)을 기준으로 한다.

## 6. Glossary
- **재공:** 등록됐지만 아직 완료되지 않은 차량
- **실적:** 완료된 차량 수와 공정별 처리 기록
- **상태 / 이벤트:** 상태는 "지금 어떤가"(덮어씀), 이벤트는 "무슨 일이 있었나"(쌓음)
- **`ts` / 수신 시각:** 보낸 쪽이 메시지에 적은 시각 / M8이 받은 시각
- **시계 차이:** 수신 시각 − `ts`
- **미래 시각 메시지:** `ts`가 수신 시각보다 뒤인 메시지. 보낸 PC 시계가 빠를 때 생긴다
- **회차:** 같은 차량이 같은 공정을 다시 거칠 때의 번호(재작업)
- **순서 이상:** START 없이 END가 오는 것처럼 순서가 맞지 않게 도착한 이벤트
- **fixture:** 인터페이스 계약의 예시 메시지를 파일로 둔 것
- **재생기:** fixture를 시나리오대로 MQTT에 보내는 시험용 스크립트
- **걷는 해골:** 끝까지 한 번 도는 가장 얇은 구현

## 7. Backlog
- `plan/released`·`fms/task` 수신과 계획 진행률(B14)
- AGV 위치 이력
- 묶음 저장 (측정 후 판단, D-012)
- 거부 메시지 저장 표
- 경보 모듈(M9) 연동
- 3D 화면 연결
- 가동률 화면 표시
- AGENTS.md §13 "계획 파일은 머지 후 삭제"를 SDD 방식으로 바꾸는 규칙 PR (D-001)
- Redis 구현 3곳(현재 상태, 중복 확인, 실시간 전송)과 메모리 대비 성능 비교, 여러 대일 때 처리 순서 보장 (D-049)
- 세션 회수·로그아웃 때 열린 WebSocket 끊기, STOMP CONNECT CSRF 여부 (D-052)
- 상태 표 화면 브라우저 눈 확인 (4단계 직접 확인에서 남음)
- D-049~D-053 ADR 반영 여부 (ADR-0008에 구현 결과)
- 운영 기준 시트에 "정지 권고 해제 유지 시간"(10초) 행 추가 요청 → 시트에서 읽게 바꾸기 (D-057)
- INV_TRIP을 인버터 trip 값(`equip/{id}/data`, T3-13)으로 판단 (D-059)
- FMS `fms/task` `eta_s` 기반 `EtaSource` 구현 (D-056), 키트 결품 원인(키트 데이터)
- 검사 라인 대기 권고 계산(기준값 11/17, 인버터 가속 시간 값 필요) (D-060)
- ~~재생기에 정지 권고 장면 시나리오, 실제 앱으로 직접 확인~~ (11/16 반영, D-063). 상태 표 화면 확인은 하지 않음(PR #20이 화면 대체)
- ~~V4 변경안(남은 노드 수 저장)~~ 만들지 않음: 번호 겹침(성원 님 투입 계획 표가 V4). 재시작 직후는 AGV state를 기다리는 방식으로 바꿈(D-065)
- FMS(PR #17)·AGV 시뮬레이터(T3-21) 담당에게: 주문을 끝내면 `nodeStates`·`edgeStates`를 빈 배열로 (계약 3.9, D-064)
- ~~`nodeStates`·`edgeStates`가 없는 AGV state를 거부할지~~ 거부하지 않고 받되 "모름", 개수(`missingNodeStatesCount`)와 AGV별 첫 경고 로그 (D-065). 남은 것: 이 개수를 화면·운영 지표로 보여 줄지
- 노드 그래프 거리로 ETA(통로 노드에 선 AGV, 주행 중 AGV의 남은 경로) 제안 검토 (D-064)
- 성재원 님 PR #20 `mappers.js`에 `margin_state` 알리기 (D-062)
- `ScenarioPlayer`(백엔드 테스트 재생기)에 `resend`·`mute`·소수 초 지원 (필요해지면, D-063)
- 정지 권고 CANNOT_CLEAR(셀 고장) 장면, NO_RISK(열린 권고 중 메인 라인이 빔) 장면 추가 여부
- 감사 로그(권고 확인)를 조성원 님 감사 로그 모듈과 연결 (계약 §5)
- `JsonMasterDataProvider`와 그 테스트 정리 여부 (D-055)
- D-018~D-021 서지우 확인. D-020은 설비 DAS 담당·작업지시서 작성자, D-021은 AGV 시뮬레이터·FMS 담당 확인
- ADR-0019(VDA 5050)에 버전 2.1.0과 중복 판단 키 반영 (D-021)
- 가동률 계획 정지 처리 11/17 현업 확인 (D-024)
- 토픽 속 ID와 payload ID 불일치 거부, 사양별 라우팅 검사, 중복 Set 크기 제한
- M8 → M9 값 전달 방식 (검사 라인 대기 정지 권고, D-035)
- 검사 라인 대기 정지 기준·재가동 여유 값 11/17 현업 확인 (운영 기준 33~34행)
- ~~compose `backend` 서비스에 `MQTT_URL`·기준정보 폴더 마운트 추가~~ (11/16 반영)
- 저장 실패 시 메모리와 DB 어긋남 처리 (D-041)
- 복구 시간 측정(하루 분량 차량 이벤트), retained 상태로 인한 재시작 직후 옛 상태 표시 (D-043)
- `docs/design/users-schema.md`의 "Flyway 반영안 아직 반영하지 않음" 문구 갱신 (T3-6 담당)
- D-040·D-042·D-043 ADR 반영 여부
