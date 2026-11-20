# T3-8 결정 기록

- 계획: [plan.md](plan.md)
- 규칙
  - **지우지 않고 아래로 쌓는다.** 결정을 바꾸면 새 번호로 적고, 옛 결정에 "→ D-0xx로 대체"만 덧붙인다.
  - **영향도:** foundation = 프레임워크·핵심 구조처럼 스펙의 근간 / significant = 여러 모듈에 영향 / local = 이 작업 안에서만 영향
  - foundation·significant 결정은 `docs/adr/`에도 올리거나 기존 ADR 상태를 바꾼다.
  - 기존 결정(ADR, AGENTS.md, 인터페이스 계약)과 부딪히면 **충돌** 칸에 적는다.
- 출처 표기: "제안 → 선택". 11/16 결정은 grill 인터뷰(3라운드)에서 Claude가 제안하고 서지우가 선택했다.

---

## D-001 SDD 문서 위치와 보관

- 날짜: 2026-11-16
- 문제: plan.md·decision.md를 어디에 두고, 머지 후 남길 것인가.
- 검토한 옵션
  1. `docs/sdd/<이슈>/`에 두고 둘 다 남김
  2. 모듈 코드 옆(`backend/.../tracking/`)에 둠
  3. AGENTS.md대로 `docs/plan/<이슈>.md`에 두고 머지 후 삭제
- 선택: 1
- 근거: 여러 모듈에 걸친 작업(재생기, 화면, compose)도 한곳에 둘 수 있다. decision은 누적이 원칙이라 삭제하면 안 된다. 브랜치는 머지 후 지우고 문서는 main에 남는다.
- 출처: Claude 제안 → 서지우 선택
- 영향도: significant (팀 전체 문서 방식)
- 충돌: **AGENTS.md §13 컨텍스트 관리 4번 "PR이 머지되면 지운다"와 충돌.** 규칙 변경은 사람이 승인하는 별도 PR로 제안한다(Backlog).

## D-002 골격을 main 기준으로 다시 올림

- 날짜: 2026-11-16
- 문제: PR #3(골격)이 main과 Git 이력 뿌리가 달라 머지할 수 없다.
- 검토한 옵션
  1. main에서 새 브랜치를 만들어 골격 파일을 옮기고 새 PR(#7), PR #3는 머지 후 닫음
  2. `--allow-unrelated-histories`로 PR #3를 강제 병합
- 선택: 1
- 근거: 이력이 깔끔하고 리뷰가 쉽다. 파일 내용은 PR #3와 같다(차이 없음 확인).
- 출처: Claude 제안 → 서지우 선택
- 영향도: foundation (모든 백엔드·프론트 작업의 출발점)
- 충돌: 없음. 후속으로 `feat/T3-6-backend-init`을 새 main 기준으로 rebase해야 한다.

## D-003 재생기가 보내는 토픽

- 날짜: 2026-11-16
- 문제: 재생기가 어떤 토픽까지 흉내 낼 것인가.
- 검토한 옵션
  1. M8이 받는 4종(`equip/*/status`, `line/*/status`, `vehicle/event`, `uagv/*/state`)
  2. 오늘 쓰는 7종 전부(`plan/released`, `fms/task`, `uagv/*/order` 포함)
- 선택: 1
- 근거: 계획·task는 M8 핵심이 아니고, 계획 진행률(B14)과 함께 나중에 붙이면 된다. 범위를 줄여 정오 목표를 지킨다.
- 출처: Claude 제안 → 서지우 선택
- 영향도: local
- 충돌: 없음

## D-004 MQTT 클라이언트

- 날짜: 2026-11-16
- 문제: Spring에서 MQTT를 어떻게 받을 것인가.
- 검토한 옵션
  1. Eclipse Paho Java 클라이언트를 `MessageSubscriber` 인터페이스 뒤에 둠
  2. Spring Integration MQTT
- 선택: 1
- 근거: 코드가 얇고 동작이 다 보인다. 골격의 `DbClock` 패턴처럼 테스트에서 가짜 구현으로 바꿀 수 있다(AGENTS.md §5).
- 출처: Claude 제안 → 서지우 선택
- 영향도: significant (OnTrack·FMS가 같은 방식을 쓸 가능성)
- 충돌: 없음. `build.gradle` 의존성 추가라 PR에서 승인받는다(AGENTS.md §10).

## D-005 Flyway 도입

- 날짜: 2026-11-16
- 문제: 첫 업무 테이블을 만들면서 스키마 관리 도구를 정해야 한다.
- 검토한 옵션
  1. Flyway, 첫 마이그레이션(V1)에 M8 테이블만
  2. `schema.sql` 수동 관리
- 선택: 1
- 근거: 변경 이력이 Git에 남고 리뷰할 수 있다. "반영된 마이그레이션은 고치지 않고 새 파일로"(AGENTS.md §6)와 맞는다. 지금 정하지 않으면 팀원마다 테이블을 다르게 만든다.
- 출처: Claude 제안 → 서지우 선택
- 영향도: foundation
- 충돌: ADR-0007(제안)을 **채택**으로 바꾼다. ADR-0001의 "마이그레이션 도구 TBD"를 해소한다.
- → 첫 마이그레이션 번호(V1에 M8 표)는 D-040으로 대체 (V1 users, V2 M8)

## D-006 저장소 테스트에 Testcontainers

- 날짜: 2026-11-16
- 문제: `ON CONFLICT`, `timestamptz`를 어떻게 테스트할 것인가.
- 검토한 옵션
  1. Testcontainers(실제 PostgreSQL)로 저장소 테스트 몇 개, 나머지는 순수 JUnit
  2. H2 같은 메모리 DB
  3. 저장소 테스트 생략
- 선택: 1
- 근거: 두 기능은 PostgreSQL에서만 제대로 확인된다. CI(GitHub Actions)에는 Docker가 있다.
- 출처: Claude 제안 → 서지우 선택
- 영향도: significant
- 충돌: ADR-0013(제안)을 **채택**으로 바꾼다. 의존성 추가 승인 필요.

## D-007 화면 범위

- 날짜: 2026-11-16
- 문제: 걷는 해골의 화면을 어디에 어떻게 만들 것인가.
- 검토한 옵션
  1. 골격 Vue 앱에 차량·설비·AGV 상태 표 한 페이지
  2. 3D 목업에 연결
- 선택: 1
- 근거: 3D는 T3-12 몫이고, 이 작업의 목적은 데이터가 끝까지 흐르는 것을 보이는 것이다.
- 출처: Claude 제안 → 서지우 선택
- 영향도: local
- 충돌: 없음

## D-008 순서가 뒤바뀐 공정 이벤트

- 날짜: 2026-11-16
- 문제: QoS 1에서는 순서가 바뀌거나 같은 메시지가 두 번 올 수 있다. START 없이 END가 오면 어떻게 할 것인가.
- 검토한 옵션
  1. 거부
  2. 이벤트 시각(`ts`) 기준으로 기록하고 "순서 이상" 표시
- 선택: 2
- 근거: 실적이 빠지는 것이 순서가 어긋나 보이는 것보다 나쁘다. 표시가 있어 나중에 찾을 수 있다.
- 출처: Claude 제안 → 서지우 선택
- 영향도: local (설비 DAS가 순서를 보장하면 표시가 생기지 않는다)
- 충돌: 없음

## D-009 미래 시각 허용 오차

- 날짜: 2026-11-16
- 문제: `ts`가 수신 시각보다 뒤인 메시지(보낸 PC 시계가 빠른 경우)를 어떻게 처리할 것인가.
- 검토한 옵션
  1. 5초까지 허용, 넘으면 거부 + 경고
  2. 전부 허용
  3. 1초 넘으면 거부
- 선택: 1
- 근거: PC 시계는 조금씩 다르다. 5초를 넘으면 그 PC 시계가 크게 틀렸다는 신호다. 근본 대책은 NTP 동기화(실행 전제)다.
- 출처: Claude 제안 → 서지우 선택
- 영향도: local
- 충돌: 없음. 기능 명세서 비기능 요구 N03과 연결된다.

## D-010 첫 마이그레이션 테이블

- 날짜: 2026-11-16
- 문제: V1에 어떤 테이블을 둘 것인가.
- 검토한 옵션
  1. 현재 상태 4개(`equipment_state`, `line_state`, `agv_state`, `vehicle`) + 이력 2개(`vehicle_step_event`, `equipment_event`)
  2. 이벤트 하나에 모두 쌓고 상태는 매번 계산
- 선택: 1
- 근거: 화면과 재시작 복구는 현재 상태를 바로 읽어야 한다. 이력 표는 `msg_id` UNIQUE와 자연키 UNIQUE(`vehicle_step_event`: 차체 번호·공정·단계·회차)를 건다(AGENTS.md §6). 거부된 메시지는 표 대신 로그와 개수로 남긴다.
- 출처: Claude 제안 → 서지우 선택
- 영향도: significant (다른 모듈이 이 표를 읽을 수 있음)
- 충돌: 없음. 마이그레이션 파일은 사람이 리뷰한다(AGENTS.md §10).
- → 차량 표 이름(`vehicle`, `vehicle_step_event`)은 D-037로 대체

## D-011 설비 이력 저장 기준

- 날짜: 2026-11-16
- 문제: 1초마다 오는 설비 상태를 모두 저장할 것인가.
- 검토한 옵션
  1. 상태가 바뀔 때만 `equipment_event`에 저장, AGV 위치는 현재 상태만
  2. 모두 저장
- 선택: 1
- 근거: 모두 저장하면 설비 20대 기준 하루 약 170만 줄(설계값 계산, 20 × 86,400)이고 대부분 같은 값이다.
- 출처: Claude 제안 → 서지우 선택
- 영향도: local
- 충돌: 없음. AGV 위치 이력은 Backlog.

## D-012 저장 방식

- 날짜: 2026-11-16
- 문제: 메시지마다 바로 저장할 것인가, 묶어서 저장할 것인가.
- 검토한 옵션
  1. 건별 저장으로 시작, 묶음 저장은 측정 후 판단
  2. 처음부터 묶음 저장
- 선택: 1
- 근거: 초당 수십 건(설계값)이면 건별 저장으로 충분할 가능성이 크다. 측정하지 않고 최적화하지 않는다.
- 출처: Claude 제안 → 서지우 선택
- 영향도: local
- 충돌: ADR-0020은 묶음 저장을 "장점"으로 들었지만 의무는 아니어서 충돌은 아니다. 측정 후 다시 본다.

## D-013 보낸 곳별 시계 차이 기록

- 날짜: 2026-11-16
- 문제: PC 시계가 틀렸을 때 원인을 어떻게 빨리 찾을 것인가.
- 검토한 옵션
  1. 메시지마다 "수신 시각 − `ts`"를 보낸 곳(설비·AGV ID)별 최근 값으로 기록
  2. 기록하지 않음
- 선택: 1
- 근거: 어느 PC 시계가 틀렸는지 바로 보인다. 통신 상태 기능(C10)의 일부로 쓰고, JUnit으로 쉽게 테스트된다.
- 출처: Claude 제안 → 서지우 선택
- 영향도: local
- 충돌: 없음

## D-014 재생기 형태와 시나리오

- 날짜: 2026-11-16
- 문제: 재생기를 어떻게 만들고 무엇을 재생할 것인가.
- 검토한 옵션
  1. Python 스크립트가 시나리오 파일(JSON Lines: 지연 초, 토픽, fixture)을 읽어 발행
  2. Node-RED inject 노드로 흉내
- 선택: 1
- 근거: 파일 하나로 상황을 고치고 다시 돌리기 쉽다. 기본 시나리오에 테스트 상황(정상 2대, NG 재작업, 고장·복구, 중복, 순서 뒤바뀜, 5초 끊김, 미래 시각)을 모두 넣어 화면에서 눈으로 확인한다.
- 출처: Claude 제안 → 서지우 선택
- 영향도: local
- 충돌: 없음

## D-015 단계와 완료 기준

- 날짜: 2026-11-16
- 문제: 작업을 어떻게 나누고 언제 끝났다고 볼 것인가.
- 검토한 옵션
  1. 5단계(fixture·재생기 / 핵심 로직 / 연결·저장 / 화면 / 문서·PR), 단계마다 확인 가능한 완료 기준
  2. 기능 단위로 끝까지 하나씩
- 선택: 1
- 근거: 단계마다 테스트로 끝을 확인할 수 있고, 시간이 모자라면 앞 단계까지만 PR로 낼 수 있다.
- 출처: Claude 제안 → 서지우 선택
- 영향도: local
- 충돌: 없음

## D-016 시간 박스

- 날짜: 2026-11-16
- 문제: 팀원이 참고하려면 언제까지 머지돼야 하는가.
- 검토한 옵션
  1. 정오까지 1~3단계 PR, 화면(4단계)은 넘기면 다음 PR
  2. 다 될 때까지 한 PR
- 선택: 1
- 근거: 팀원들이 오후 작업에서 구조와 테스트를 참고할 수 있어야 한다. 팀원은 이 PR을 기다리지 않고 인터페이스 계약 기준으로 먼저 시작한다.
- 출처: Claude 제안 → 서지우 선택
- 영향도: local
- 충돌: 없음

## D-017 Mosquitto를 compose 기본 서비스로

- 날짜: 2026-11-16
- 문제: 개발 중 브로커를 어떻게 띄울 것인가.
- 검토한 옵션
  1. DB처럼 프로필 없이 기본으로 뜨는 서비스, 이미지 태그는 2.x 특정 태그로 고정
  2. `app` 프로필에만 넣음
- 선택: 1
- 근거: 개발할 때도 브로커가 필요하다. `latest`는 금지(AGENTS.md §2). 정확한 태그는 구현할 때 확인해 이 문서에 덧붙인다.
- 출처: Claude 제안 → 서지우 선택
- 영향도: significant (모든 팀원의 개발 환경)
- 충돌: 없음. `compose.yml` 변경이라 사람이 리뷰한다(AGENTS.md §10).
- 덧붙임 (11/16, 1단계): 태그는 `eclipse-mosquitto:2.0.22`. Docker Hub 설명상 2.x에는 2.1 계열(`2.1.2-alpine`)과 2.0 계열(`2.0.22`)이 있다. 2.0 계열을 고른 이유는 설정 동작(listener를 적어야 외부 접속 허용)을 확인했고, 같은 계열(2.0.18)로 저장소 설정 파일을 직접 띄워 시험했기 때문이다. 설정 파일은 `infra/mosquitto/mosquitto.conf`.

---

아래 D-018~D-021은 1단계 구현 중 나온 결정이다. Claude가 정해 구현했고 **서지우 확인 전**이다. 리뷰에서 다르게 정하면 새 번호로 적는다.

## D-018 재생기 시나리오는 바뀐 것만 적고, 상태 토픽은 재생기가 1초마다 다시 보낸다

- 날짜: 2026-11-16
- 문제: 설비·라인 status와 AGV state는 계약상 "바뀔 때 + 1초"로 온다. M8은 5초 동안 안 오면 통신 끊김으로 본다. 시나리오에 1초마다 줄을 적으면 basic만 2,600줄이 넘는다.
- 검토한 옵션
  1. 시나리오에는 바뀌는 것만 적고, 재생기가 상태 토픽의 마지막 값을 1초마다 새 `msg_id`·지금 시각으로 다시 보냄. 끊김은 `mute`로 만듦
  2. 1초마다의 메시지를 모두 시나리오에 적음
  3. 재전송 없이 보냄 (M8이 5초 뒤 모두 통신 끊김으로 봄)
- 선택: 1
- 근거: 실제 설비 DAS와 같은 모양이 되고, 시나리오가 191줄로 읽을 수 있다. 토픽은 payload의 ID로 만들어 토픽과 내용이 어긋나지 않게 했다. `set`에는 fixture에 있는 필드만 허용해 오타를 막는다.
- 출처: Claude 제안 → 서지우 확인 전
- 영향도: local
- 충돌: 없음. D-014(재생기 형태)를 구체화한 것이다.

## D-019 `spec`은 기준정보 사양 코드(`CARGO` 등)를 쓴다

- 날짜: 2026-11-16
- 문제: 인터페이스 계약 예시는 `"spec":"S2"`(셀 번호)인데, 기준정보 사양 시트의 코드는 `CARGO`, `PASSENGER`, `WAV`, `CHASSIS`다. 계약 1장은 "식별자는 기준정보 시트의 ID를 그대로 쓴다"고 한다.
- 검토한 옵션
  1. 사양 시트의 `spec_code`
  2. 셀 번호(`S1`~`S4`)
- 선택: 1
- 근거: 사양과 셀은 1:1이 아니다. `CARGO`는 S2 또는 넘치면 S4로 가고, `CHASSIS`는 셀이 없다. 셀은 `STEP` 이벤트의 `step_id`로 알 수 있다.
- 출처: Claude 제안 → 서지우 확인 전
- 영향도: significant (설비 DAS, 생산 시뮬레이터, 투입 계획 업로드, M8)
- 충돌: **인터페이스 계약 3.5, 3.6 예시와 충돌.** 이 브랜치에서 예시를 `CARGO`, `PASSENGER`로 고쳤다.

## D-020 STEP 단계 순서: BF·OUT은 ARRIVE→END, 재작업은 START→END를 다시

- 날짜: 2026-11-16
- 문제: 계약 3.5는 "공정마다 ARRIVE→START→END"인데, 기준정보 라우팅 시트는 BF·OUT에 시작 시각이 없다(`has_start_time` = 아니오). 이대로 두면 설비 DAS가 BF에 START를 안 보낼 때 M8이 모든 BF END를 "순서 이상"으로 잘못 표시한다. NG 뒤 재작업을 어떻게 보낼지도 정해져 있지 않았다.
- 검토한 옵션
  1. 라우팅 시트를 따름: BF·OUT은 ARRIVE→END. `result`는 판정이 있는 공정(셀, Q1~Q3)의 END에만. 재작업은 같은 공정에서 START→END를 다시(ARRIVE 없음), 받는 쪽은 START 수로 회차를 셈
  2. 모든 공정에 ARRIVE→START→END (BF의 START는 의미 없는 값을 만들어야 함)
- 선택: 1
- 근거: 기준정보가 더 구체적이고, BF 대기 시간(`END − ARRIVE`) 계산과 맞다. 재작업은 같은 자리에서 다시 하므로 ARRIVE가 없다.
- 출처: Claude 제안 → 서지우 확인 전. **설비 DAS 담당과 작업지시서 작성자 확인 필요**
- 영향도: significant (설비 DAS, 생산 시뮬레이터, M8)
- 충돌: **인터페이스 계약 3.5 "공정마다 ARRIVE→START→END"와 충돌.** 이 브랜치에서 3.5에 예외와 재작업 규칙을 적었다.

## D-021 AGV state는 VDA 5050 2.1.0 그대로, 중복 판단은 `serialNumber` + `headerId`

- 날짜: 2026-11-16
- 문제: 계약 3장은 "모든 메시지에 `msg_id`와 `ts`"인데, 3.9는 "VDA 5050 표준 형식"이다. VDA 5050 state에는 `msg_id`·`ts`가 없고 `headerId`·`timestamp`(UTC)가 있다. 버전과 시각 형식도 정해져 있지 않았다.
- 검토한 옵션
  1. 표준 그대로. `version` `2.1.0`, `timestamp`는 UTC `YYYY-MM-DDTHH:mm:ss.ffZ`(2.1.0 스키마 설명), 중복 판단은 `serialNumber` + `headerId`
  2. OnTrack용으로 `msg_id`·`ts`를 덧붙임
- 선택: 1
- 근거: 표준 도구·라이브러리와 그대로 맞고, 계약 3.9와도 맞다. `headerId`는 토픽마다 1씩 늘어나므로 같은 AGV에서 같은 값이 다시 오면 중복이다. 필수 필드 목록은 VDA5050 저장소 `2.1.0` 태그의 `json_schemas/state.schema`에서 확인했고, fixture 테스트가 이 목록을 검사한다.
- 출처: Claude 제안 → 서지우 확인 전. **AGV 시뮬레이터·FMS 담당 확인 필요**
- 영향도: significant (AGV 시뮬레이터, FMS, M8)
- 충돌: **인터페이스 계약 3장 첫 문단 "모든 메시지에 `msg_id`와 `ts`"와 충돌.** 이 브랜치에서 VDA 5050 예외 문장과 3.9 규칙을 더했다. `loadType`(`BODY`, `KIT`)과 `mapId`(`plant-east`)도 함께 정했다.
- → 중복 판단 키는 D-029로 대체 (`timestamp` 추가)

---

아래 D-022~D-028은 2단계 구현 중 나온 결정이다. D-024는 서지우가 선택했고, 나머지는 Claude가 정해 구현했으며 **서지우 확인 전**이다.

## D-022 메시지 record는 받은 그대로, JSON은 이미 있는 Jackson 3

- 날짜: 2026-11-16
- 문제: MQTT 메시지를 어떤 형태로 읽고, JSON 라이브러리는 무엇을 쓸 것인가.
- 검토한 옵션
  1. 메시지 record는 받은 그대로(코드 값은 문자열, 숫자는 `Integer`/`Double`), 검사는 `MessageValidator`에서. JSON은 web 스타터에 이미 있는 Jackson 3.1.7(`tools.jackson.databind`)
  2. record에 enum·`int`를 바로 씀
- 선택: 1
- 근거: 빠진 숫자 필드가 0이 아니라 null이 되어 MISSING_FIELD로 잡힌다. 없는 코드 값도 파싱 오류가 아니라 INVALID_VALUE로 나뉜다. enum은 M8이 직접 만드는 상태가 있는 설비(`EquipState`, COMM_LOST 포함)에만 쓴다. Jackson 3은 Gradle 캐시에서 버전을 확인했고 `build.gradle` 변경은 없다.
- 출처: Claude 제안 → 서지우 확인 전
- 영향도: local
- 충돌: 없음
- → "enum은 M8이 만드는 상태가 있을 때만"에 따라 라인 상태도 enum이 됨 (D-032)

## D-023 계약 테스트 범위와 fixture 위치

- 날짜: 2026-11-16
- 문제: "fixture의 모든 필드가 빠짐없이 읽힌다"를 어떻게 확인하고, VDA 5050은 어디까지 읽을 것인가.
- 검토한 옵션
  1. OnTrack 메시지 4종은 모르는 필드가 있으면 실패하게 읽고, fixture의 모든 필드 값이 record에서 같게 나오는지 비교. AGV는 머리 필드 + 계약 3.9 필드만 record로 읽고 나머지는 무시
  2. VDA 5050 state 전체를 record로 만듦
- 선택: 1
- 근거: OnTrack이 쓰지 않는 VDA 필드까지 만들면 코드만 늘어난다. 운영 파서는 계약대로 모르는 필드를 무시한다("필드를 더하는 것은 자유"). fixture는 `build.gradle`을 바꾸지 않으려고 테스트에서 `../docs/design/fixtures`를 직접 읽는다.
- 출처: Claude 제안 → 서지우 확인 전
- 영향도: local
- 충돌: 없음

## D-024 가동률 정의와 상태별 누적 시간

- 날짜: 2026-11-16
- 문제: U9 가동률을 어떻게 계산할 것인가. 저장소 문서에 정의가 없다.
- 검토한 옵션
  1. RUN / (RUN+IDLE+STOP+FAULT). 대기도 손실로 본다
  2. RUN / (RUN+FAULT)
  3. RUN / (RUN+IDLE+FAULT). STOP은 계획 정지로 보고 뺀다
- 선택: 1. COMM_LOST는 실제 상태를 모르므로 분모에서 뺀다. 결과는 숫자와 함께 상태별 누적 시간(RUN, IDLE, STOP, FAULT, COMM_LOST)을 들고 있어 정의를 바꿀 수 있다(`StateDurations`). 시간 기준은 M8 수신 시각(`Clock`). 끊김 구간은 판정한 시각부터 센다(마지막 신호~판정 사이 약 5초는 직전 상태로 들어감).
- 근거: AGV가 늦어 셀이 기다리는 시간이 가동률에 드러나 OnTrack 목적과 맞다.
- 출처: Claude 제안 → 서지우 선택 (상태별 누적 시간을 함께 두는 것은 서지우 요청)
- 영향도: significant (화면, 경보 판단이 이 숫자를 쓸 수 있음)
- 충돌: 없음. **계획 정지(휴식 시간) 처리와 정의는 11/17 현업 피드백에서 확인 필요.**

## D-025 검사 경계값과 시계 차이 기록 시점

- 날짜: 2026-11-16
- 문제: 5초 경계에서 받을지, 거부된 메시지의 시계 차이를 남길지.
- 검토한 옵션
  1. 미래 시각은 5초 **초과**만 거부(5.0초는 받음). 통신 끊김은 마지막 수신 후 5초 **이상**. 시계 차이는 미래 시각 검사 전에 기록
  2. 경계를 반대로, 거부된 메시지는 기록 안 함
- 선택: 1
- 근거: D-009 "5초까지 허용"과 계약 "5초 동안 안 오면"을 글자 그대로 따랐다. 시계 차이는 시계가 틀린 PC를 찾는 단서라 거부된 메시지일수록 남겨야 한다. 처리 순서: 파싱 → 검사 → 시계 차이 → 미래 시각 → 중복 → 반영. 라인 status 통신 끊김은 이번 비범위.
- 출처: Claude 제안 → 서지우 확인 전
- 영향도: local
- 충돌: 없음
- → "라인 status 통신 끊김은 비범위"는 D-032로 대체

## D-026 STEP 처리 규칙

- 날짜: 2026-11-16
- 문제: 늦게 온 START, 등록 전 STEP, 완료를 어떻게 처리할 것인가.
- 검토한 옵션
  1. 회차 = 같은 공정의 START 수(D-020). 늦게 온 START는 START 칸이 비어 있고 ts가 END보다 앞이면 그 칸을 채움(새 회차 아님). 등록 전 STEP은 차량을 만들고 순서 이상 표시. 완료 = `OUT` END
  2. 늦은 START도 새 회차, 등록 전 STEP은 거부
- 선택: 1
- 근거: D-008 "거부하지 않고 기록 + 표시"를 따른다. 2는 순서만 바뀐 정상 차량을 재작업으로 잘못 센다.
- 출처: Claude 제안 → 서지우 확인 전
- 영향도: local
- 충돌: 없음
- → 회차 규칙은 D-030으로 대체 (늦은 ARRIVE, END 전 START 반복)

## D-027 중복 기억과 동시성

- 날짜: 2026-11-16
- 문제: 중복 키를 어디에 기억하고, 여러 스레드에서 상태를 어떻게 지킬 것인가.
- 검토한 옵션
  1. 중복 키는 메모리 Set(재시작하면 비움, 3단계 DB `UNIQUE`가 최종 방어). 상태 Map은 `ConcurrentHashMap`에 바뀌지 않는 record를 통째로 넣음. `handle`·`checkCommLost`는 `synchronized`
  2. 잠금 없이 `ConcurrentHashMap`만
- 선택: 1
- 근거: 메시지 하나가 여러 Map(중복, 시계 차이, 상태, 이력)을 바꾸므로 한 묶음으로 처리해야 한다. 읽는 쪽(REST·화면)은 잠금 없이 완성된 record만 본다. 초당 수십 건(설계값)이라 잠금 비용은 문제 안 될 것으로 본다(측정 안 함).
- 출처: Claude 제안 → 서지우 확인 전
- 영향도: local
- 충돌: 없음. 중복 Set 크기 제한은 Backlog.
- → 중복 키·상태 Map의 "메모리에 직접" 부분은 D-049로 대체 (인터페이스 뒤, 보관 시간 10분, 끝난 키 정리). `synchronized`는 그대로

## D-028 시계 차이의 "보낸 곳"과 AGV 중복 키 위험

- 날짜: 2026-11-16
- 문제: 보낸 곳 ID가 없는 메시지의 시계 차이를 어디에 묶고, AGV 중복 키에 문제가 없는가.
- 선택: 설비·구역·AGV는 메시지의 ID, 차량 이벤트는 `vehicle-event` 하나로 묶는다. AGV 중복 키는 계약대로 `serialNumber` + `headerId`.
- 근거: 차량 이벤트에는 보낸 설비 ID가 없다.
- 출처: Claude 제안 → 서지우 확인 전
- 영향도: local
- 충돌: 없음. **확인 필요:** AGV 시뮬레이터를 다시 켜면 `headerId`가 0부터 다시 시작한다. M8이 계속 떠 있으면 재시작 후 메시지가 중복으로 버려질 수 있다. D-021 확인 때 키에 `timestamp`를 더할지 정한다.
- → AGV 중복 키 위험은 D-029로 해소

---

아래 D-029~D-038은 11/16 리뷰 반영이다. 리뷰 요청은 서지우가 했고, 구현 세부는 Claude가 정했다.

## D-029 AGV 중복 키에 `timestamp`를 더한다

- 날짜: 2026-11-16
- 문제: `serialNumber` + `headerId`만 보면 AGV 시뮬레이터를 다시 켰을 때 `headerId`가 0부터 다시 시작해, M8이 새 메시지를 중복으로 버린다(D-028의 위험).
- 검토한 옵션
  1. 키 = `serialNumber` + `headerId` + `timestamp`
  2. `headerId`가 줄어들면 재시작으로 보고 기억을 지움
- 선택: 1
- 근거: QoS 1 재전송은 세 값이 모두 같고, 재시작한 AGV는 `timestamp`가 다르다. 2는 순서가 바뀐 메시지와 재시작을 구분하지 못한다. 테스트: 같은 `headerId`라도 `timestamp`가 다르면 받음 / 셋 다 같으면 버림.
- 출처: 서지우 리뷰 요청 → Claude 구현
- 영향도: significant (AGV 시뮬레이터, FMS도 같은 규칙을 쓰면 좋다)
- 충돌: 인터페이스 계약 3.9와 fixture README의 "`serialNumber` + `headerId`"를 이 브랜치에서 고쳤다. D-021을 대체한다.

## D-030 회차는 END 뒤에만 늘린다

- 날짜: 2026-11-16
- 문제: START가 먼저 오고 ARRIVE가 늦게 오면 새 회차가 생겼다. END 전에 START가 또 와도 회차가 늘었다.
- 검토한 옵션
  1. 새 회차는 그 공정이 END된 뒤 ARRIVE 또는 START가 다시 올 때만. END 전의 늦은 ARRIVE는 같은 회차의 빈칸을 채우고 순서 이상으로 표시. END 전 START 반복은 무시
  2. 회차 = START 수 (D-026 그대로)
- 선택: 1
- 근거: D-020 NG 재작업(END 뒤 START→END)과 맞고, 도착 순서만 바뀐 정상 차량을 재작업으로 세지 않는다. 늦은 START(END보다 앞선 ts)는 D-026대로 빈칸을 채운다.
- 출처: 서지우 리뷰 요청 → Claude 구현
- 영향도: local
- 충돌: D-026의 회차 규칙을 대체한다.

## D-031 공정 목록은 seq 순서 List, IN 공정 포함

- 날짜: 2026-11-16
- 문제: `MasterData.steps`가 `Map.copyOf`라 순서가 보장되지 않았다. 라우팅(`routing.json`)은 IN(seq 1)부터 12행인데 IN이 빠져 있었다.
- 검토한 옵션
  1. `List<StepDef>`를 seq로 정렬해 두고 `step(id)`로 찾음. 같은 seq인 셀 S1~S4는 ID 순. `StepDef`에 `seq` 추가
  2. `LinkedHashMap`
- 선택: 1
- 근거: 넣는 쪽이 순서를 잘못 줘도 결과가 seq 순이다. 공정이 13개뿐이라 선형 검색으로 충분하다. IN에는 START가 없다(라우팅 `has_start_time` = 아니오). 계약 3.5의 `step_id` 목록에는 IN이 없지만(등록은 `BODY_REGISTERED`), 라우팅에 있으므로 STEP으로 와도 받는다.
- 출처: 서지우 리뷰 요청 → Claude 구현
- 영향도: local
- 충돌: 없음

## D-032 라인 통신 끊김, 판정 시간은 기준정보 값

- 날짜: 2026-11-16
- 문제: `line/{zone_id}/status`도 상태 토픽인데 끊김 판정이 없었다. 판정 시간 5초가 코드 상수였다.
- 검토한 옵션
  1. 설비와 같은 방식으로 판정(마지막 수신 후 판정 시간 이상). 라인 이력은 저장하지 않음. 판정 시간은 `MasterData.commLostAfter`(운영 기준 "통신 끊김 판정 시간")를 설비·라인·AGV가 같이 씀. 라인 상태는 `LineCondition` enum(RUN, STOP, BLOCKED, COMM_LOST)
  2. 라인은 판정하지 않음
- 선택: 1
- 근거: 11/16 결정(메인 라인은 가볍게)에 따라 현재 상태만 바꾼다. 운영 기준 값은 현업 확인 후 바뀔 수 있어 코드에 숫자를 두지 않는다. 미래 시각 허용 5초(D-009)는 기준정보가 아니라 팀 결정이라 상수로 남겼다. 테스트: 4.9초 정상 / 5초 COMM_LOST / 다시 오면 복귀, 기준정보를 10초로 바꾸면 5초에 끊기지 않음.
- 출처: 서지우 리뷰 요청 → Claude 구현
- 영향도: local
- 충돌: D-025의 "라인 status 통신 끊김은 비범위"를 대체한다.

## D-033 테스트 기준정보를 기준정보 JSON과 맞춤 (Q-CV1 포함)

- 날짜: 2026-11-16
- 문제: 테스트 기준정보의 설비가 6대뿐이라 검사 라인 인버터 `Q-CV1` 상태가 "없는 ID"로 거부됐다.
- 선택: 설비는 `equipment.json` 23대 전체, 공정은 `routing.json`, AGV·사양은 `agvs.json`·`specs.json`과 같게 둔다(확인 결과 AGV·사양은 이미 같았다). 구역은 `line/{zone_id}/status`를 보내는 IN, M1~M5, BF만 둔다(계약 2장). JSON을 실행 중에 읽는 기능은 만들지 않는다(M7 담당).
- 근거: 재생기 basic이 `Q-CV1`을 보내므로 M8이 받아야 한다.
- 출처: 서지우 리뷰 요청 → Claude 구현
- 영향도: local
- 충돌: 없음
- → "JSON을 실행 중에 읽는 기능은 만들지 않는다"는 D-042(임시 구현)로 대체

## D-034 재생기 basic에 검사 라인 대기 장면

- 날짜: 2026-11-16
- 문제: 검사 라인 대기 정지 권고(D-035)를 시연할 장면이 없었다.
- 선택: `Q-CV1` status를 0초 RUN, 101초 STOP, 112초 RUN으로 보낸다.
- 근거: basic에서 차량 2는 98초에 Q3를 끝내고 100초에 출고하며, 차량 3은 115초에 Q1에 온다. 요청한 시각과 실제 시나리오가 맞아 조정하지 않았다. 재가동은 도착 3초 전이다. 재생기 테스트가 세 상태 변화의 순서·시각과 "차량 2 출고 뒤 정지, 차량 3 도착 전 재가동"을 확인한다.
- 출처: 서지우 리뷰 요청 → Claude 구현
- 영향도: local
- 충돌: 없음

## D-035 검사 라인 대기 정지 권고(S17, `INSPECTION_IDLE`)는 M9가 계산

- 날짜: 2026-11-16
- 문제: 셀에서 차가 오지 않아 검사 라인이 오래 놀 때의 권고를 어디서 만들 것인가.
- 선택: OnTrack 경보 모듈(M9)이 계산하고, 지금은 Vue에만 `/topic/alerts`로 띄운다(인터페이스 계약 4장 "검사 라인 대기 정지 권고"). M8(이 작업)은 계산하지 않는다.
- M8이 M9에 넘겨야 할 값 (지금 M8이 이미 들고 있음)
  - `Q-CV1` 상태: `EquipmentState`의 `state`(RUN/STOP/FAULT/COMM_LOST)와 `stateSince`
  - 셀에서 작업 중인 차: `Vehicle.steps`에서 셀(S1~S4) 회차의 `startedAt`이 있고 `endedAt`이 없는 차. 셀 작업 경과 = 지금 − `startedAt`
  - 셀이 없는 `CHASSIS`: BF END 시각(BF→Q1 운반 시작)
  - 차량 위치(현재 공정): 각 차의 마지막 `StepRecord`
  - 셀 사이클(구역 시트), 운반 거리(운반 구간 시트), 적재 속도(운영 기준 시트)는 기준정보에서 M9가 직접 읽는다
- 기준값: 기준정보 운영 기준 33행(검사 라인 대기 정지 기준), 34행(검사 라인 재가동 여유). **값은 11/17 현업 피드백에서 정한다.**
- 출처: 11/16 팀 결정 → 기록은 Claude
- 영향도: significant (M8 → M9 인터페이스)
- 충돌: 없음. M8 → M9 전달 방식(메서드 호출, 이벤트)은 M9 작업에서 정한다.

## D-036 인버터 쓰기는 MQTT로 하지 않는다

- 날짜: 2026-11-16
- 문제: 검사 라인 대기 정지 권고를 본 사람이 `Q-CV1`을 어떻게 멈추는가.
- 선택: MQTT로 명령을 보내지 않는다(인터페이스 계약 2장 "설비 쓰기는 MQTT로 보내지 않는다"). 작업자 HMI(현장 미니 PC의 설비 조작 화면)가 기본이고, 안 되면 미니 PC의 Node-RED가 Modbus TCP로 `Q-CV1`의 운전·정지만 쓴다. 관제에는 `equip/Q-CV1/status`가 STOP으로 보인다.
- 근거: 기준정보 태그 시트 3행(`Q-CV1` 운전 지령 `0x0006`)의 접근이 예전 "읽기만"에서 11/16에 "작업자 HMI 쓰기 (정지·운전만)"로 바뀌었다. 쓰면 모터가 움직이므로 처음 쓰기 전에 강사님 안전 확인(비상 정지 위치 포함)이 필요하다.
- 출처: 11/16 팀 결정 → 기록은 Claude
- 영향도: significant (설비 DAS, 작업자 HMI)
- 충돌: 없음. 문서·코드의 "SMWP"는 "작업자 HMI"로 쓴다(AGENTS.md §11). 이 브랜치의 T3-8 문서·코드에는 "SMWP"가 없었다. `tools/master-data/xlsx2json.py`의 변환표(`SMWP` → `작업자 HMI`)와 그 테스트는 바꾸는 기능 자체라 그대로 둔다.

## D-037 차량 표 이름: `work_order`, `work_order_step`, `work_order_event`

- 날짜: 2026-11-16
- 문제: D-010의 `vehicle`, `vehicle_step_event`는 차량 1대의 작업 지시라는 뜻과 단계별 최종 상태가 드러나지 않는다.
- 선택 (3단계 Flyway V1에서 만든다. 마이그레이션 파일은 사람이 리뷰한다)
  - `work_order`: 차량 1행. 차체 번호 `UNIQUE`, 사양, 계획 ID·순번, 등록·완료 시각, 순서 이상 여부
  - `work_order_step`: 차량 × 공정 1행(12단계). 최종 상태(도착·시작·종료 시각, 판정), 재작업 횟수. `UNIQUE (body_no, step_id)`
  - `work_order_event`: 받은 차량 이벤트 전부, 회차 포함. `msg_id` `UNIQUE`, 자연키 `UNIQUE (body_no, step_id, phase, round)`
  - 나머지 표(`equipment_state`, `line_state`, `agv_state`, `equipment_event`)는 D-010 그대로
- 근거: 화면은 `work_order_step`을 바로 읽고, 재시작 복구와 감사는 `work_order_event`로 한다. 시간 컬럼은 `timestamptz`(AGENTS.md §6).
- 출처: 서지우 리뷰 요청 → 기록은 Claude
- 영향도: significant (다른 모듈이 읽는 표)
- 충돌: D-010의 차량 표 이름을 대체한다.
- → "3단계 Flyway V1에서 만든다"는 D-040으로 대체 (V2). 단계 표의 최종 칸은 D-040 참고

## D-038 `tracking` 안을 계층 폴더로 나눈다

- 날짜: 2026-11-16
- 문제: AGENTS.md §5(11/16 결정)는 기능 패키지 안에 계층 폴더를 두라고 한다. 2단계 코드는 `tracking`과 `tracking/message`뿐이었다.
- 선택
  - `tracking/domain`: Vehicle, StepRecord, StepDef, MasterData, ProductionSummary, EquipmentState, EquipState, EquipmentEvent, StateDurations, LineState, LineCondition, AgvStatus
  - `tracking/service`: TrackingService, VehicleTracker, EquipmentTracker, LineTracker, AgvTracker, MessageValidator, DuplicateFilter, HandleResult
  - `tracking/dto`: 메시지 record 4종, IncomingMessage, MessageParser, RejectReason, RejectedMessageException
  - 테스트도 같은 구조. 테스트 도우미(Messages, MutableClock, TestMasterData)는 `tracking/support`
- 근거: 제안 안에서 `EquipmentEvent`(설비 상태 변화 기록, `equipment_event` 표와 1:1)와 새로 생긴 `LineCondition`은 domain에 두었다. 패키지가 갈라져서 domain record의 변경 메서드(`Vehicle.addStep` 등)를 `public`으로 열었다. 동작은 바꾸지 않았다.
- 출처: 서지우 제안 → Claude 조정 → 서지우 확인
- 영향도: local
- 충돌: 없음

---

아래 D-039~D-047은 3단계(MQTT 연결 + Flyway + 저장소) 결정이다. 의존성(D-039)과 마이그레이션(D-040)은 서지우가 승인했고, 복구 중 알림을 막는 것(D-044)은 서지우 요청이다. 나머지 구현 세부는 Claude가 정했고 **서지우 확인 전**이다.

## D-039 3단계 의존성

- 날짜: 2026-11-16
- 문제: MQTT·Flyway·Testcontainers를 어떤 모듈로 더할 것인가 (`build.gradle`은 사람이 승인, AGENTS.md §10).
- 검토한 옵션
  1. `spring-boot-starter-flyway` + `flyway-database-postgresql`, `org.eclipse.paho.client.mqttv3:1.2.5`, `testcontainers-junit-jupiter` + `testcontainers-postgresql` (6줄)
  2. 1에 `spring-boot-testcontainers`(`@ServiceConnection`)와 Mosquitto 전용 모듈을 더함
- 선택: 1
- 근거: 버전은 Boot 4.1.2 BOM(Flyway 12.4.0, Testcontainers 2.0.5)이 관리한다(Gradle 캐시의 BOM 파일에서 확인). Paho는 BOM 밖이라 Maven Central 최신 1.2.5를 적었다(`maven-metadata.xml` 확인). Mosquitto는 Testcontainers 본체의 `GenericContainer`로 충분하고, DB 주소는 `@DynamicPropertySource`로 넣어 의존성을 하나 줄였다. Testcontainers 2.x는 모듈 이름이 `testcontainers-postgresql`로, 클래스가 `org.testcontainers.postgresql.PostgreSQLContainer`로 바뀌었다.
- 출처: Claude 제안 → 서지우 승인
- 영향도: significant (모든 백엔드 개발자의 빌드)
- 충돌: 없음. ADR-0007(Flyway), ADR-0013(Testcontainers)은 이미 채택. T3-6의 security·validation 줄과 rebase 때 충돌 없이 합쳐졌다.

## D-040 마이그레이션 버전과 표 구조

- 날짜: 2026-11-16
- 문제: Flyway 첫 파일을 몇 번으로 하고 M8 표를 어떻게 둘 것인가.
- 선택
  - `V1__create_users.sql`: T3-6 `docs/design/users-schema.sql`을 그대로 옮김(첫 주석 줄만 다름). Flyway가 이 PR로 처음 들어오므로 users 표도 함께 넣는다(서지우 요청, **조성원 님 리뷰 필요**). T3-6 `UserPostgresIntegrationTest`는 원본 `users-schema.sql`을 읽으므로 영향 없음(실행해서 확인)
  - `V2__create_tracking.sql`: 표 7개. 상태 표(현재 1행) `work_order`, `work_order_step`, `equipment_state`, `line_state`, `agv_state` / 이력 표 `work_order_event`, `equipment_event`
  - 모든 표에 대리키 `id` + 자연키 `UNIQUE`, 시간은 모두 `timestamptz`, 값 범위 CHECK는 `MessageValidator`와 같은 기준
  - `work_order.status`는 공통 코드 "작업지시 상태"(`IN_PROGRESS`, `DONE`). 등록 전에 STEP이 온 차량은 `spec`이 비어 있다
  - `work_order_step.rework_count`는 `round - 1`을 DB가 계산(GENERATED). 두 값이 어긋날 수 없다
  - `work_order_event` 자연키 `(body_no, event_type, step_id, phase, round)`에 `NULLS NOT DISTINCT`(PostgreSQL 15+). `msg_id`만 다른 `BODY_REGISTERED`도 차량당 1행
  - `equipment_state`에 상태별 누적 ms 5칸(D-024 가동률 재료)
  - AGV 이벤트 표는 만들지 않음: 지금 도메인이 AGV 이벤트를 만들지 않고, 복구에는 현재 상태면 된다. M9에서 끊김 이력이 필요하면 새 마이그레이션으로 더한다
- 근거: 화면과 복구는 상태 표를 바로 읽고, 감사와 차량 복구는 이벤트 표로 한다(D-037).
- 출처: Claude 제안 → 서지우 승인 (V1 옮기기는 서지우 요청)
- 영향도: significant (다른 모듈이 읽는 표, 팀 DB)
- 충돌: D-005·D-010·D-037의 "V1에 M8 표"를 V2로 대체한다. **이미 손으로 users 표를 만든 개발 DB는 Flyway가 "기록 없는 비어 있지 않은 스키마"로 보고 멈춘다.** `docker compose down -v`로 DB 볼륨을 지우고 다시 띄워야 한다(PR 설명에 적음).

## D-041 저장 방식: 메시지 1건마다 한 트랜잭션으로 바로 저장

- 날짜: 2026-11-16
- 문제: 메모리 상태를 언제, 어떤 단위로 DB에 쓸 것인가.
- 검토한 옵션
  1. 건별 동기 저장. `TrackingService.handle()`이 메모리에 반영한 직후 저장소를 부르고, 메서드 전체를 `@Transactional` 하나로 묶음
  2. 묶음 저장(큐에 모았다가 N건 또는 N초마다)
- 선택: 1 (D-012 그대로)
- 근거: 차량 메시지 하나가 표 3개(`work_order`, `work_order_event`, `work_order_step`)를 바꾸므로 한 묶음이어야 한다. 초당 수십 건(설계값)이라 건별로 충분할 것으로 본다(측정 안 함). 재생기 basic 2,782건을 실제 앱으로 받았을 때 저장 오류 0건(속도는 재지 않음).
- 출처: Claude 제안 → 서지우 확인 전
- 영향도: local
- 충돌: 없음. **남은 문제:** 저장이 실패하면 DB만 롤백되고 메모리는 이미 바뀐 상태다. 상태 토픽은 1초마다 다시 와서 맞춰지지만, 차량 이벤트는 그 메시지가 DB에서 빠진다(QoS 1 확인 응답은 이미 갔음). 실패는 로그(`메시지 저장 실패`)로 남는다.

## D-042 기준정보는 인터페이스 + JSON 파일 임시 구현

- 날짜: 2026-11-16
- 문제: M8은 실행 중에 기준정보가 필요한데, M7(기준정보 DB·API)은 조성원 님이 만드는 중이다.
- 선택
  - `tracking/service/MasterDataProvider` 인터페이스, 임시 구현 `tracking/repository/JsonMasterDataProvider`가 `docs/design/master-data/*.json`을 읽는다. 폴더는 `ontrack.tracking.master-data-dir`(환경 변수 `MASTER_DATA_DIR`, 기본 `../docs/design/master-data` = backend 폴더에서 실행하는 기준)
  - 설비 `equipment.json`, AGV `agvs.json`, 사양 `specs.json`, 통신 끊김 판정 시간 `settings.json`의 "통신 끊김 판정 시간"(초)
  - 공정 `routing.json`. 셀 행("사양 시트의 셀 (S1~S4)")은 사양 시트의 기본·넘침 셀 중 구역 시트에서 `zone_type`이 "셀"인 것으로 펼친다. `CHASSIS`의 셀 칸이 null이 아니라 "없음"이라서 구역 시트로 거른다(테스트가 찾음)
  - 라인 status를 보내는 구역 = 라우팅에서 `BF`까지(IN, M1~M5, BF, 계약 2장)
  - 테스트: 읽은 결과가 손으로 적은 `TestMasterData.basic()`과 같다
- 근거: M7이 생기면 `TrackingConfig`의 빈 하나만 바꾸면 된다.
- 출처: 서지우 지시 → Claude 구현
- 영향도: significant (M7과의 경계)
- 충돌: D-033의 "JSON을 실행 중에 읽는 기능은 만들지 않는다(M7 담당)"를 이 임시 구현으로 대체한다. **남은 문제:** backend Docker 이미지에는 `docs/`가 없어 `--profile app`으로 띄우면 기준정보 폴더가 없다는 오류로 뜨지 않는다. compose 변경안(폴더 마운트, `MQTT_URL`)을 PR 설명에 적었다.
- → compose 남은 문제는 11/16 서지우 승인으로 해소: `backend`에 `./docs/design/master-data`를 읽기 전용 볼륨(`/app/master-data`)으로 붙이고 `MQTT_URL`·`ONTRACK_SERVER_NO`를 넘긴다
- → 임시 JSON 빈은 D-055로 대체 (M7 `MasterDataTrackingProvider` 사용)

## D-043 재시작 복구 방식

- 날짜: 2026-11-16
- 문제: 서버를 다시 켜면 메모리 상태를 어떻게 다시 만들 것인가 (통합 I3).
- 선택
  - 설비·라인·AGV: 상태 표를 그대로 넣는다. 설비는 최근 이력 20개도 넣는다(창 함수 `row_number()`로 설비별로 자름)
  - 차량: `work_order_event`를 받은 순서(`id`)대로 `VehicleTracker`에 다시 적용한다. 회차·순서 이상 판단이 처음 받을 때와 같은 코드로 다시 계산된다
  - 마지막 수신 시각은 **복구한 시각**으로 둔다. 꺼져 있던 동안 못 받은 것은 당연하므로, 복구 후 판정 시간(5초) 안에 다시 오지 않을 때만 통신 끊김으로 본다(테스트: 4.9초 RUN, 5초 COMM_LOST)
  - 순서: 복구 → 구독 시작 → 1초 판정 (`TrackingRunner`, `SmartLifecycle`)
  - MQTT는 지속 세션(`cleanSession=false`). 꺼져 있던 동안의 QoS 1 메시지를 브로커가 모아 두었다가 다시 보낸다
- 근거: 상태 표만으로 차량을 만들면 재작업 1회차 기록이 사라진다. 이벤트 재적용은 실시간과 같은 코드라 결과가 같다(테스트로 `Vehicle` 전체 비교).
- 출처: Claude 제안 → 서지우 확인 전
- 영향도: significant (재시작 동작)
- 충돌: 없음. 실제 앱으로 확인: 재생기 basic 뒤 재시작 → "M8 복구: 설비 7, 라인 7, AGV 6, 차량 이벤트 95", 재시작 후 DB 줄 수 그대로. **확인 필요:** 복구 시간은 차량 이벤트 수에 비례한다(하루 분량은 측정 안 함). 상태 토픽은 retained라 재시작 직후 브로커가 마지막 값을 다시 보내, 끊김(COMM_LOST)이던 설비가 판정 시간 동안 옛 상태로 돌아갈 수 있다.

## D-044 복구 중에는 바깥으로 알리지 않는다: 플래그 대신 길을 나눔

- 날짜: 2026-11-16
- 문제: 이벤트를 다시 적용할 때 WebSocket·경보(M9) 같은 바깥 알림이 나가면 안 된다. 복구 중인지 어떻게 표시할 것인가.
- 검토한 옵션
  1. 길을 나눔. 바깥 알림 통로는 `TrackingListener` 하나이고, `handle()`(실시간 메시지)과 `checkCommLost()`(판정)만 부른다. `restore()`는 tracker만 직접 부르고 저장소 저장·알림을 거치지 않는다. tracker는 알림 통로를 갖고 있지 않다
  2. `restoring` 플래그를 두고 알림 직전마다 검사
- 선택: 1
- 근거: 플래그는 검사를 하나 빠뜨리면 알림이 샌다. 길을 나누면 복구 코드에서 알림을 부를 방법 자체가 없다. 복구한 차량 msg_id는 중복 기억에 넣어, 지속 세션으로 다시 온 같은 메시지를 DUPLICATE로 버린다(3회차 END가 새로 생기지 않음). 테스트: 복구 후 알림 0건, 복구 뒤 실시간 메시지는 1건.
- 출처: 서지우 요청 → Claude 구현
- 영향도: significant (4단계 WebSocket, M9가 이 통로를 쓴다)
- 충돌: 없음. 알림은 "받아서 반영한 메시지마다" 나간다(1초 재전송 포함). 화면 갱신 빈도 제한(AGENTS.md §8)은 4단계에서 한다.

## D-045 DB·브로커 없는 테스트와 Docker 없는 PC

- 날짜: 2026-11-16
- 문제: Flyway가 들어가자 T3-6 API 테스트 81개가 깨졌다(앱 시작 때 `localhost:5433` 접속 실패). 그 테스트들은 DB 없이 컨텍스트를 띄우는 방식이다.
- 선택
  - `src/test/resources/application.properties`에 `spring.flyway.enabled=false`, `ontrack.tracking.enabled=false`. main의 `application.yml`과 파일 이름이 달라 둘 다 읽힌다. T3-6 파일은 고치지 않았다
  - M8 빈은 `TrackingConfig`의 `@ConditionalOnProperty(ontrack.tracking.enabled, 기본 true)`로 묶는다
  - 실제 PostgreSQL을 쓰는 테스트는 `@DynamicPropertySource`로 다시 켠다
  - Testcontainers 테스트는 `@Testcontainers(disabledWithoutDocker = true)`: Docker 없는 PC에서는 건너뛰고, CI(ubuntu)에서는 돈다
- 근거: 테스트 기본값 한 곳만 바꿔 다른 팀원 코드를 건드리지 않는다.
- 출처: Claude 제안 → 서지우 승인 (Docker 없을 때 건너뛰기)
- 영향도: significant (모든 백엔드 테스트의 기본값)
- 충돌: 없음. **확인 필요:** CI에서 Testcontainers 테스트가 건너뛰지 않고 도는지 CI 로그로 확인한다.
- → Docker 없을 때 건너뛰는 규칙은 D-048로 대체 (CI에서는 건너뛰지 않음)

## D-046 끝까지 테스트는 Java로 보내고, 재생기는 실제 앱으로 따로 확인

- 날짜: 2026-11-16
- 문제: "Mosquitto 컨테이너 + 재생기 basic 일부로 끝까지"를 자동 테스트로 어떻게 할 것인가.
- 검토한 옵션
  1. 자동 테스트(`MqttEndToEndTest`)는 Mosquitto 컨테이너(compose와 같은 이미지·설정 파일)에 테스트가 fixture로 만든 메시지를 Paho로 보냄. 재생기 basic 전체는 실제 앱으로 한 번 돌려 결과를 기록
  2. 자동 테스트에서 `replay.py`를 프로세스로 실행
- 선택: 1
- 근거: 백엔드 CI 작업에는 Python·paho-mqtt가 없고, basic은 134초가 걸린다. 자동 테스트는 retained 상태, 같은 msg_id 재전송, 4종 토픽 저장을 확인한다.
- 실제 앱 확인 (11/16): 일회용 PostgreSQL 17 + `eclipse-mosquitto:2.0.22` + `gradlew bootRun` + `replay.py basic`(2,782건)
  - `work_order` 3대, 모두 `DONE`(출고 3대), 순서 이상 1대
  - `work_order_event` 95행(차량 메시지 96건 중 같은 msg_id 1건 제외)
  - NG 재작업: `PV5-261116-0003` S4 1회차 NG01 → 2회차 OK(`rework_count` 1)
  - 미래 시각 거부 1건(`S2-EQ1`, 6초), 저장 오류 0건
  - `Q-CV1` 이력 RUN → STOP → RUN(D-034 장면), 재생이 끝난 뒤 설비 7대 COMM_LOST
- 출처: Claude 제안 → 서지우 확인 전
- 영향도: local
- 충돌: 없음

## D-047 MQTT 코드와 조립 코드의 위치

- 날짜: 2026-11-16
- 문제: AGENTS.md §5 계층 폴더에 MQTT 구독과 시작·정지 코드를 어디에 둘 것인가.
- 선택
  - `tracking/mqtt`: `MessageSubscriber`(인터페이스), `PahoMessageSubscriber`, `MqttSettings`. HTTP의 controller처럼 바깥에서 들어오는 입구다
  - `tracking/config`: `TrackingConfig`(빈 조립), `TrackingRunner`(복구 → 구독 → 판정)
  - `tracking/repository`: `TrackingRepository`, `JdbcTrackingRepository`, `TrackingSnapshot`, `JsonMasterDataProvider`
  - `tracking/service`: `MasterDataProvider`, `TrackingListener`, `TrackingChange` 추가
  - `TrackingService`는 `@Bean`으로 만들어 생성자 주입. 기존 2인자 생성자는 "저장·알림 없이 메모리만"으로 남겨 2단계 테스트를 바꾸지 않았다
- 근거: `auth/config`(T3-6)와 같은 이름. `mqtt`는 새 폴더라 리뷰에서 이름을 정해도 된다.
- 출처: Claude 제안 → 서지우 확인 전
- 영향도: local
- 충돌: AGENTS.md §5 예시 폴더(controller/service/repository/domain/dto)에 `mqtt`, `config`가 없다. 꼭 필요한 입구·조립 코드라 더했다.

## D-048 CI에서는 Testcontainers 테스트를 건너뛰지 않는다

- 날짜: 2026-11-16
- 문제: `disabledWithoutDocker`는 CI에서 Docker를 못 찾아도 조용히 건너뛰고 통과한다. CI 로그(Gradle 기본 출력)에는 테스트별 건너뜀이 찍히지 않아, "CI 통과"만으로 실제로 돌았는지 알 수 없다. 저장소가 비공개라 인증 없이 CI 로그를 읽을 수도 없었다.
- 검토한 옵션
  1. 테스트 코드만 바꿈: `@RequiresDocker`(`DockerOrCiCondition`). Docker가 있으면 돈다 / 없는 PC는 건너뜀 / `CI=true`(GitHub Actions가 넣음)면 Docker가 없어도 돈다 → 컨테이너를 못 띄워 실패
  2. 직접 확인(Actions 작업 시간·로그)
  3. `build.gradle`에 건너뛴 테스트를 로그에 찍는 설정 (§10)
- 선택: 1
- 근거: CI 통과가 곧 "Testcontainers 테스트가 실제로 돌았다"는 증거가 된다. `build.gradle`·`ci.yml`을 건드리지 않는다. 판단 규칙은 단위 테스트 3개(있음 / 없는 PC / CI)로 확인했다.
- 출처: Claude 제안 → 서지우 선택
- 영향도: local (Testcontainers 테스트 4개 클래스)
- 충돌: D-045의 `disabledWithoutDocker = true`를 대체한다. **확인하지 못한 것:** 이 PC에서 Docker를 끈 채 건너뛰는지는 실제로 돌려 보지 않았다(규칙은 단위 테스트로만 확인).

---

아래 D-049~D-054는 4단계(WebSocket + 조회 API + 상태 표 화면) 결정이다. 의존성(D-050), Redis 자리(D-049)의 방향, 목록 범위(D-054)는 서지우가 정했다. 나머지 구현 세부는 Claude가 정했고 **서지우 확인 전**이다.

## D-049 확장 시 Redis로 교체할 자리 3곳, 지금은 메모리. 원본은 DB

- 날짜: 2026-11-16
- 문제: OnTrack을 여러 대 띄우면 서버 메모리에 있는 값이 서버마다 달라진다. 아키텍처에 Redis가 들어갔고, 최종 때 메모리와 성능을 비교한다.
- 선택 (인터페이스는 `tracking/service`·`common/realtime`, 메모리 구현은 `tracking/repository`·`common/realtime`. D-042 `MasterDataProvider`와 같은 방식)
  1. **현재 상태** `CurrentStateStore` / `InMemoryCurrentStateStore`: 설비·라인·차량·AGV 최신값과 설비 최근 이력 20개. 메서드는 단건 get/put과 전체 목록뿐. 값은 바뀌지 않는 record(그대로 JSON → 나중에 Redis Hash/JSON). 마지막 수신 시각은 record 안에 함께 저장하고, 통신 끊김 판정이 여기서 읽는다(나중에 TTL로 대체 가능). tracker 4개는 Map을 들지 않는다
  2. **중복 확인** `DuplicateFilter.firstTime(key, ttl)` / `InMemoryDuplicateFilter`: 확인과 기록을 한 번에(`ConcurrentHashMap.compute`, 나중에 `SET NX EX`). 보관 시간은 `TrackingService.DUPLICATE_TTL` 10분. QoS 1 재전송은 보통 몇 초 안에 온다(가정). 차량 이벤트는 10분이 지나도 DB `msg_id UNIQUE`가 한 번 더 막는다. 메모리 구현은 1만 번 부를 때마다 끝난 키를 지운다(그전에는 중복 Set이 끝없이 커졌다)
  3. **실시간 전송** `RealtimePublisher` / `StompRealtimePublisher`(Spring STOMP 단순 브로커, 나중에 Redis Pub/Sub)
  - Redis 구현과 의존성은 이번 PR에 넣지 않는다(다음 작업). `TrackingConfig`의 빈만 바꾸면 된다
  - 원본은 DB다. 메모리(나중에 Redis)는 빠르게 읽기 위한 사본이고, 재시작하면 DB로 다시 채운다(D-043)
- 근거: 기존 테스트 240개를 하나도 고치지 않고 통과(refactor 커밋 `de6e3a6`). 메모리 구현 테스트 8개: 같은 키 두 번 → 두 번째 false, 16개 스레드가 동시에 불러도 true 한 번, TTL이 지나면 다시 true, 끝난 키 정리
- 출처: 서지우 요청(인터페이스 모양 지정) → Claude 구현
- 영향도: significant (여러 대 배포, 성능 비교)
- 충돌: D-027("중복 기억은 메모리 Set")을 이 인터페이스로 대체한다. **확인 필요:** Redis로 바꾸면 tracker의 "읽고 → 판단하고 → 쓰기"가 서버 사이에서 원자적이지 않다. 지금은 `TrackingService.handle()`의 `synchronized`(서버 한 대 안에서만 유효)가 막고 있다. 여러 대일 때는 장비별로 한 서버만 받게 나누거나(MQTT 공유 구독) 잠금이 필요하다

## D-050 WebSocket 구조: 알림 통로 하나 → 조회 DTO → 전송 인터페이스

- 날짜: 2026-11-16
- 문제: M8 상태 변화를 어떤 길로, 어떤 모양으로 화면에 보낼 것인가.
- 선택
  - 의존성: `spring-boot-starter-websocket`(Boot 4.1.2 BOM, spring-messaging·spring-websocket 7.0.10, tomcat-embed-websocket 11.0.27), 프론트 `@stomp/stompjs` ^7.5.0(설치 7.5.0). 서지우 승인
  - 길: `TrackingService` → `TrackingListener`(D-044의 통로 하나) → `RealtimeTrackingListener` → `TrackingQueryService`(DTO) → `RealtimePublisher` → `/topic/*`. 복구(restore)는 리스너를 부르지 않으므로 복구 중 전송 0건(D-044 그대로, 테스트로 확인)
  - 모양: 자원마다 DTO 하나. **목록 항목 = 상세 = WS 메시지**(계약 §4 "상세와 같은 모양"). 화면은 ID로 찾아 덮어쓰기만 한다. 예시는 `docs/api/tracking.md`(구현 전에 먼저 커밋, 성재원 님 공유)
  - 위치: 채널 상수·전송·`/ws` 설정은 `common/realtime`(M9 경보도 같은 통로를 쓴다), 리스너·조회·DTO·컨트롤러는 `tracking/service`·`dto`·`controller`
  - 순환 참조: `TrackingService`가 생성자에서 리스너 목록을 받으므로, 리스너는 조회 서비스를 `ObjectProvider`(테스트는 `Supplier`)로 알림이 올 때 꺼낸다
  - 컨트롤러·조회·리스너는 `ontrack.tracking.enabled`일 때만 만든다(D-045, T3-6 테스트는 그대로)
  - 시각은 `+09:00`(T3-6 `UserListItemResponse`와 같음)
  - 테스트: REST·WS 테스트는 M8을 켜되 DB·브로커 없이(`TrackingWebTestConfig`: 시험 기준정보, `TrackingRepository.NONE`, 아무것도 안 받는 구독기). 끝까지 테스트 하나만 PostgreSQL + Mosquitto 컨테이너
- 근거: REST와 WS가 같은 변환 코드를 쓰므로 모양이 어긋날 수 없다.
- 출처: Claude 제안 → 서지우 승인(계획)
- 영향도: significant (3D 화면, M9가 쓰는 통로)
- 충돌: 없음. **남은 문제:** 전송은 `handle()`의 트랜잭션 안에서 나간다. 저장이 실패해 롤백돼도 화면에는 이미 나갔다. 메모리도 이미 바뀌어 있으므로 화면과 메모리는 같다(D-041의 남은 문제와 같은 범위)

## D-051 AGV 초당 2번 제한: 최신값 덮어쓰기 + 0.1초 타이머

- 날짜: 2026-11-16
- 문제: 계약 §4 "AGV 위치는 AGV마다 초당 2번까지". 그 사이 값은 어떻게 할 것인가.
- 검토한 옵션
  1. 마지막으로 보낸 지 0.5초가 지났으면 바로 보내고, 아니면 최신값만 맡아 둔다. 0.1초 타이머가 보낼 차례가 된 맡은 값을 보낸다
  2. 0.5초마다 무조건 모아서 보냄(첫 값도 최대 0.5초 늦음)
  3. 0.5초 안의 값은 버림(멈춘 AGV의 마지막 위치가 안 갈 수 있음)
- 선택: 1 (`LatestValueThrottle<T>`, Clock 주입)
- 근거: 첫 값은 바로 가고, 마지막 값은 버리지 않는다. 늦어지는 시간은 최대 0.5초 + 0.1초. 테스트: 0.0·0.2·0.4·0.6·0.8초에 바뀌면 1초 안에 2번(v1, v3)만 나가고 v5는 1.0초에 나간다 / 1초 지나면 다시 바로 나간다 / AGV마다 따로 센다
- 실제 확인: 재생기 basic(AGV state 초당 1번)에서 AGV마다 1초 창 최대 2건, 최소 간격 0.896초. 재생기가 초당 1번만 보내서 제한이 실제로 걸리는 장면은 자동 테스트로만 확인했다
- 출처: 서지우 지시(최신값 덮어쓰기, Clock) → Claude 구현
- 영향도: local
- 충돌: 없음

## D-052 WebSocket 보안: HTTP 연결 요청에서 세션 확인, 같은 출처만, 화면 SEND 막음

- 날짜: 2026-11-16
- 문제: 로그인 세션이 있어야 연결된다(계약 §4). T3-6 `SecurityConfig`를 바꿔야 하는가.
- 선택
  - `SecurityConfig`는 바꾸지 않는다. `/ws` 연결 요청은 HTTP GET이라 기존 "그 밖의 요청은 로그인" 규칙을 탄다. 세션 없으면 401 `UNAUTHENTICATED`(T3-6 형식)
  - 허용 출처를 적지 않는다: Spring 기본값은 같은 출처만 받는다. 다른 사이트 페이지가 관제 요원의 쿠키로 몰래 연결하는 것(CSWSH)을 막는다. Vite는 Host를 바꾸지 않고 넘기고(`changeOrigin` 없음), nginx는 `Host $http_host`(포트 포함)로 넘긴다
  - `StompInboundGuard`: 화면이 보내는 STOMP 프레임은 CONNECT(사용자 있음)·SUBSCRIBE(`/topic/` 아래만)만 받는다. **SEND는 거부**: 단순 브로커는 받은 SEND를 구독자에게 그대로 돌려서, 막지 않으면 로그인한 누구나 다른 관제 화면에 가짜 설비 상태를 띄울 수 있다
  - `spring-security-messaging`(메시지 권한 규칙)은 쓰지 않는다: 의존성이 하나 늘고, 지금은 "받기만" 규칙 하나면 된다
- 근거: 테스트로 확인: 세션 없이 `/ws` → 401, STOMP 연결 실패 / 다른 사용자가 `/topic/equipments`로 보낸 가짜 값이 구독자에게 안 감(SEND 차단을 빼면 이 테스트가 실패하는 것도 확인) / 실제 앱: Vite 프록시로 같은 출처 연결 성공, `Origin: http://evil.example`은 403
- 출처: Claude 제안 → 서지우 확인 전
- 영향도: significant (보안)
- 충돌: 없음. **남은 문제:** 관리자가 세션을 회수하거나 로그아웃해도 이미 열린 WebSocket은 끊기지 않는다(세션 끝 이벤트로 WS 세션을 닫는 처리는 없음). CSRF 토큰은 STOMP CONNECT에서 확인하지 않는다(같은 출처 검사로 대신)

## D-053 화면 갱신 제한: 0.5초 묶음 + 같은 내용 건너뛰기

- 날짜: 2026-11-16
- 문제: 설비 상태는 1초마다 다시 오고 AGV는 초당 2번까지 온다. 값이 올 때마다 다시 그리지 않는다(AGENTS.md §8).
- 선택 (`frontend/src/realtime/updateBuffer.js`)
  - 받은 값은 "채널 + ID"마다 마지막 값만 남기고, 0.5초에 한 번 모아서 반영한다(반영 1번 = 다시 그리기 1번)
  - 지금 화면 값과 JSON이 같으면 반영하지 않는다. REST로 채운 값도 "화면 값"으로 기억한다(`seed`)
  - 다시 연결되면 REST로 목록을 다시 받는다(끊긴 동안 놓친 값)
- 근거: vitest로 확인: 같은 변경이 두 번 오면 갱신 1번, 화면 값과 같은 값은 갱신 0번, 0.5초 안 여러 번 → 마지막 값 1번
- 출처: Claude 제안 → 서지우 확인 전
- 영향도: local (3D 화면은 따로 정할 수 있다)
- 충돌: 없음. **한계:** 설비 1초 재전송은 `last_ts`·`last_received_at`이 매번 달라서 "같은 내용"이 아니다. 그래서 설비 표는 1초에 한 번 다시 그린다(0.5초 묶음으로 상한)

## D-054 설비·구역·AGV 목록은 기준정보 전부, 못 받은 것은 상태 null

- 날짜: 2026-11-16
- 문제: 목록에 메시지를 받은 것만 낼 것인가, 기준정보 전부를 낼 것인가.
- 선택: 기준정보 전부. 못 받은 것은 설비·구역 `state: null`, AGV `comm_lost: null`, 나머지 값 null, 목록 필드 `[]`. 상세도 기준정보에 있으면 200(상태 null), 없으면 404. 차량은 받은 것만(기준정보가 없음), 없으면 404
- 근거: 3D 화면이 기준정보 전체를 그려야 한다. `COMM_LOST`(받다가 끊김)와 `null`(한 번도 못 받음)을 나눈다
- 출처: 서지우 결정
- 영향도: significant (3D 화면, interface.md §4에 반영)
- 충돌: 없음

## D-055 main(#18 기준정보) 합친 뒤 MasterDataProvider 빈 중복: 임시 JSON 빈과 테스트 @Primary를 지운다

- 날짜: 2026-11-16
- 문제: PR #19에 main(#18 기준정보 모듈, #22)을 합치자 `TrackingQueryApiTest`·`RealtimeWebSocketTest` 16개가 `NoUniqueBeanDefinitionException`으로 실패했다. `MasterDataProvider` 후보가 셋이고 그중 `@Primary`가 둘이었다: #18의 `MasterDataTrackingProvider`(@Primary), 4단계 테스트의 `testMasterDataProvider`(@Primary), 3단계 `TrackingConfig`의 임시 `JsonMasterDataProvider` 빈
- 선택
  - `TrackingConfig`의 임시 JSON 빈을 지운다. D-042("M7이 생기면 이 빈만 바꾼다")와 #18 주석("합칠 때 지운다")대로다. M8은 M7의 `MasterDataTrackingProvider`를 쓴다
  - `TrackingWebTestConfig`의 `@Primary` 가짜 기준정보를 지운다. 테스트도 M7 모듈이 실제 JSON(`docs/design/master-data`, 테스트 기본값 `ontrack.master-data.enabled=true`)을 읽은 값을 쓴다(`TestMasterData`와 같은 값, D-033)
  - 쓰지 않게 된 `ontrack.tracking.master-data-dir` 설정 줄을 지운다(기존 `ontrack:` 아래 한 줄, 새 키 없음)
- 근거: 로컬 `gradlew test --rerun` 351개 중 실패 0, 건너뜀 23(T3-6·T3-11 PostgreSQL 테스트, `T3_IT_DB_URL` 필요)
- 출처: 서지우 지시(CI 실패 보고) → Claude 수정
- 영향도: significant (M8이 기준정보를 M7에서 읽는다)
- 충돌: D-042의 임시 구현을 대체한다. **남은 것:** `JsonMasterDataProvider` 클래스와 그 테스트는 쓰는 곳이 없다(지울지 팀 확인)

---

아래 D-056~D-061은 M9(경보·정지 권고) 1차 결정이다(Jira T3-19, 브랜치 `feat/T3-19-m9-alerts`). V3 표·`CONFLICT` 추가·해제 유지 시간 위치·INV_TRIP 설정·판정 스레드 하나는 서지우가 승인·지시했다. 나머지 세부는 Claude가 정했고 **서지우 확인 전**이다. 응답 모양은 `docs/api/alerts.md`.

## D-056 정지 권고 여유 계산의 오늘 버전 (ETA 근사)

- 날짜: 2026-11-16
- 문제: 계약 §4의 `ETA_agv→BF`는 FMS task의 `eta_s`와 AGV 위치로 계산하기로 했지만, FMS(`fms/task`)가 아직 없다.
- 선택 (`alert/service`, 순수 Java, 시각은 매개변수)
  - `EtaSource` 인터페이스 + 오늘 구현 `AgvPositionEtaSource`: 쉬는 차체 AGV 중 BF 출구(`ST-BF-OUT`)까지 빈 차 이동 시간(구간 거리표 `time_empty_s`)이 가장 짧은 것. 위치는 VDA 5050 `lastNodeId` → 노드 시트 `station_id`. 이미 BF 출구면 0초
  - 쉬는 AGV = 통신 정상 + `orderId` 비어 있음 + 싣지 않음 + 배터리 ≥ 충전 진입 기준 + 노드가 스테이션. 없으면 무한대(원인 메시지에 작업 중·충전 필요·통신 끊김·위치 모름·받은 적 없음 대수)
  - `t_next`: 메인 라인(구역 시트 `zone_type` 컨베이어, seq 순) 차 중 BF에 가장 가까운 것: 그 구역 시작 시각 + 택트 − 지금 + 남은 구역 수 × 택트. 라인에 차가 없으면 무한대 → 여유 +무한대(BF가 찰 일이 없음)
  - `ETA_cell_ready`: BF 맨 앞 차(BF ARRIVE가 가장 이른 차)의 목적 셀 [기본, 넘침](사양 시트) 중 가장 빨리 받을 수 있는 셀. 셀 = 사이클 − 작업 경과(START부터), 셀 설비(설비 시트 `zone_id`) 하나라도 FAULT·COMM_LOST면 무한대. S4 사이클은 "사양별 셀과 같음"이라 그 차 사양의 기본 셀 값. CHASSIS·BF가 비었으면 0
  - BF 점유는 라인 상태(`occupied`, `capacity` 없으면 운영 기준 "BF 버퍼 칸 수"). BF 라인 상태를 모르거나 통신 끊김이면 계산하지 않는다
  - 원인 순서는 여유를 더 깎은 것부터. 조치: AGV 원인 → 유휴 AGV 우선 배정, 셀 원인 → 넘침 셀(S4)이 고장이 아니면 S4 대체 투입. 키트 결품은 키트 데이터가 없어 나오지 않는다
- 근거: 테스트 16개(BF 0·1·2칸, AGV 가까움·멂·없음·작업 중 제외, 목적 셀 바쁨·고장·넘침, CHASSIS, BF 맨 앞, M5 없음, 라인 빔, 계산 안 함). FMS가 들어오면 `EtaSource` 구현만 `eta_s` 기반으로 바꾼다
- 출처: 서지우 지시(근사 방법) → Claude 구현
- 영향도: significant (정지 권고 값)
- 충돌: 없음. **한계:** 셀로 가는 중인(AGV에 실린) 차는 셀 바쁨에 넣지 않는다. 통로 중간에서 쉬는 AGV는 위치 모름으로 빠진다

## D-057 정지 권고 단계와 해제 규칙

- 날짜: 2026-11-16
- 선택 (`LineStopRiskJudge`)
  - 열기: 여유 < 주의 기준 → WARNING, < 정지 권고 기준 → CRITICAL. 무한대 음수는 CRITICAL, `margin_s` null
  - 열린 동안: 여유 < 주의 기준이면 단계를 여유에 맞춘다. 주의 기준 이상(해제 기준 미만)이면 단계를 그대로 둔다(깜빡임 방지)
  - 해제: 여유 ≥ 해제 기준인 상태가 해제 유지 시간 동안 이어지면 CLEARED. 중간에 떨어지면 처음부터 다시 센다
  - 해제 유지 시간 10초는 운영 기준 시트에 행이 없어 `application.yml`의 기존 `ontrack:` 아래 `alert.clear-hold-seconds`에 둔다(최상위 키를 새로 만들지 않음, #22 교훈). 나머지 기준값(택트, 주의 124, 정지 권고 0, 해제 154, 판정 주기 1초, 충전 진입 20%)은 모두 시트에서 읽는다. 필요한 행이 없으면 시작할 때 멈춘다
  - M5·BF가 BLOCKED면 권고를 해제한다(실제 정지는 LINE_BLOCKED 경보, B15). 막힌 동안 다시 열지 않는다
  - 계산할 수 없으면(BF 상태 모름) 아무것도 바꾸지 않고 해제 시간을 다시 센다
- 근거: 테스트: 125 정상 → 123 WARNING → −1 CRITICAL(같은 id) / 154 이상 9초 유지·10초 해제 / 153으로 떨어지면 다시 셈 / 사이 구간 단계 유지 / 막힘 해제
- 출처: 계약 §4 → 서지우 승인(10초 위치) → Claude 구현
- 영향도: significant
- 충돌: 없음. Backlog: 운영 기준 시트에 "정지 권고 해제 유지 시간" 행 추가 요청

## D-058 같은 원인 판정과 경보 표

- 날짜: 2026-11-16
- 문제: 계약 §4 "같은 원인이면 열려 있는 권고 하나를 갱신". 무엇을 "같은 원인"으로 볼 것인가, 무엇을 저장할 것인가.
- 선택
  - 같은 원인 = 같은 종류 + 같은 대상(`Alert.Key`: type, target_kind, target). 열린 것은 하나뿐이고 단계·원인 목록·여유가 바뀌면 그 한 건을 갱신한다. 원인 목록이 바뀌어도 새로 만들지 않는다(원인이 1초마다 바뀌면 권고가 깜빡이기 때문)
  - V3: `alert` 1건 = 1행(현재 모습, 갱신), 자연키 `UNIQUE (type, target_kind, target, opened_at)` + 열린 것 하나 부분 UNIQUE 인덱스, CHECK로 상태·시각 일치. `alert_event`에 열림·단계 변경·다시 열림·확인·해제(누가)만 남긴다. 1초마다 바뀌는 여유 초는 남기지 않는다
  - 저장 SQL은 자연키 `ON CONFLICT`(같은 것을 두 번 넣어도 1행), 이력은 `(alert_id, event_type, at)` `ON CONFLICT DO NOTHING`
  - `/topic/alerts`는 단계·원인·여유 초·상태가 바뀔 때만 보낸다(같은 계산이 되풀이되면 보내지 않음)
  - DB가 원본, 열린 경보는 메모리 `AlertBook`(Redis로 바꿀 자리, D-049·ADR-0021과 같은 방향)
- 근거: 테스트: 같은 원인으로 5번 다시 계산해도 1건·전송 1번 / 같은 경보 두 번 저장해도 1행 / 일회용 PostgreSQL 17에서 열린 것 두 번 거부·해제 뒤 다시 열기·ON CONFLICT 확인
- 출처: Claude 제안 → 서지우 승인(V3)
- 영향도: significant (DB, 3D 화면)
- 충돌: 없음

## D-059 기본 경보 규칙과 INV_TRIP 설정 (가정)

- 날짜: 2026-11-16
- 선택 (`BasicAlertRules`, M8 알림 통로로 받는다)
  - 설비 FAULT → EQUIP_FAULT(CRITICAL). RUN·IDLE·STOP 메시지가 오면 해제. 고장 중 통신이 끊기면 고장 경보는 그대로 둔다(고쳐졌는지 모름)
  - 통신 끊김(설비·구역·AGV) → COMM_LOST(WARNING), 다시 받으면 해제
  - 라인 BLOCKED → LINE_BLOCKED(CRITICAL), RUN·STOP이 오면 해제
  - **INV_TRIP: 설정 `ontrack.alert.inverter-equipment-ids`(지금 `[Q-CV1]`)에 있는 설비의 FAULT를 INV_TRIP으로 본다. 가정이다.** M8이 `equip/{id}/data`(trip 값)를 아직 구독하지 않기 때문이다. 내일 인버터 trip 수집(T3-13)이 들어오면 trip 값으로 바꾼다. 이름에 "인버터"가 들어갔는지로 고르지 않는다(서지우 지시)
- 근거: 테스트 7개(열기·해제·1초 재전송 중복 없음·INV_TRIP·고장 중 끊김·라인·AGV)
- 출처: 서지우 지시 → Claude 구현
- 영향도: local
- 충돌: 없음

## D-060 검사 라인 대기 권고는 자리만

- 날짜: 2026-11-16
- 선택: `InspectionIdleJudge` + `NextArrivalEstimator` 인터페이스만 둔다(지금 구현은 "모름"). 운영 기준 "검사 라인 대기 정지 기준"·"검사 라인 재가동 여유"가 "결정 필요"면 계산하지 않고 로그를 한 번 남긴다. 대상은 설정의 인버터 설비(Q-CV1)
- 근거: 기준값이 11/17 현업 피드백에서 정해진다. 테스트: 기준값이 없으면 다음 차가 한참 뒤여도 권고 없음
- 출처: 서지우 지시
- 영향도: local
- 충돌: 없음. 남은 것: 다음 차 도착 계산(계약 §4 식), "인버터 가속 시간" 기준값(시트에 없음)

## D-061 판정 스레드 하나, 재시작 복구, 같은 확인 두 번은 409

- 날짜: 2026-11-16
- 선택
  - `AlertWorker`(스레드 하나): M8 알림 처리(`AlertTrackingListener`가 넘김)와 1초 판정(운영 기준 "정지 권고 판정 주기")이 차례로 돈다. M8의 저장 트랜잭션과 떨어져 있어, 경보 저장이 실패해도 M8 저장이 롤백되지 않고 M8도 기다리지 않는다. 작업 하나가 예외로 실패해도 로그만 남기고 계속 돈다
  - 복구: `AlertRunner`가 M8(`TrackingRunner`)보다 먼저 시작해(phase 하나 작음) DB의 열린 경보를 `AlertBook`에 넣는다. 보내지 않는다. M8 복구는 알림 통로를 부르지 않으므로(D-044) 복구 중 경보 0건
  - 확인: OPEN만 확인할 수 있다. 이미 확인(ACKED)·해제(CLEARED)면 **409 `CONFLICT`**, 없으면 404. 확인한 WARNING이 CRITICAL로 오르면 다시 OPEN(확인 기록 비움, 이력 REOPENED)
  - `CONFLICT` 코드는 계약 §6 표에 있었지만 코드에 없어 `ErrorCode`·`GlobalExceptionHandler`(조성원 님 코드)에 한 줄씩만 더했다(서지우 승인, PR 설명에 적음)
  - M9는 `ontrack.tracking.enabled`와 `ontrack.alert.enabled`가 모두 참일 때만 만든다. 테스트 기본값은 꺼짐(DB 필요, D-045와 같은 방식)
- 근거: 테스트: 예외가 나도 다음 작업·다음 주기 실행 / 알림과 주기가 같은 스레드 / M8 복구 중 0건 / 재시작 복구 후 다시 계산해도 같은 id / 확인 200 → 두 번째 409 / 해제된 경보 409 / 없는 id 404
- 출처: 서지우 지시(스레드 하나, 409 쪽 선택은 Claude) → 서지우 확인 전
- 영향도: significant (API, 시작 순서)
- 충돌: 없음. **TDD 순서:** 계산 클래스(D-056~D-060)는 구현을 테스트보다 먼저 썼다(실패 먼저 확인 못 함). 저장소·서비스·REST·화면은 실패하는 테스트를 먼저 쓰고 컴파일 실패(없는 클래스 9개)·vitest 실패 3개를 확인한 뒤 구현했다

## D-062 margin_s가 null인 두 경우를 margin_state로 나눈다

- 날짜: 2026-11-16
- 문제: `margin_s`는 무한대면 `null`이다. 그런데 무한대는 두 가지다. `T_clear` 무한대(쉬는 차체 AGV 없음, 목적 셀 고장 → BF를 비울 수 없음)는 **위험**이고, `T_full` 무한대(메인 라인에 차가 없음 → BF가 찰 일 없음)는 **안전**이다. 상태 표는 `null`이면 무조건 "무한대 음수"로 보여 안전한 경우도 위험하게 보였다. 또 `Alert.update`는 단계·여유 초·원인·조치만 비교해서, 열린 권고가 CANNOT_CLEAR → NO_RISK로 바뀌어도(둘 다 `null`, 원인 같음) 저장·전송하지 않았다(화면에 위험 표시가 남음)
- 선택
  - 응답(`AlertResponse`, REST·`/topic/alerts` 같음)에 `margin_state`를 더한다: `NUMBER`·`CANNOT_CLEAR`·`NO_RISK`. 기본 경보는 `null`
  - 값은 저장된 계산 값(`calc`)에서 만든다(`MarginCalc.state()`). `margin()`과 같은 순서: `T_full` 무한대를 먼저 본다 → 둘 다 무한대면 `NO_RISK`(차가 없으면 비울 필요도 없다)
  - **DB는 바꾸지 않는다.** `calc` jsonb에 무한대는 `null`로 저장되고 읽을 때 무한대로 돌아오므로 재시작 뒤에도 같은 값이 나온다(V3 그대로)
  - `Alert.update`가 여유 상태도 비교한다. 여유 상태가 바뀌면 갱신·전송한다
  - 화면: 상태 표 한 줄이 `margin_state`로 문구를 고른다(`marginText`): 숫자 "−36초", "BF를 비울 수 없음", "만차 위험 없음", 모르면 "모름"
- 근거: 테스트(실패 먼저 확인: 컴파일 오류 = 없는 `MarginState`·`state()`·`marginState()`, vitest 3개 실패)
  - `MarginCalcTest` 4개(숫자, CANNOT_CLEAR, NO_RISK, 둘 다 무한대 → NO_RISK)
  - `AlertServiceTest` 2개: CANNOT_CLEAR로 열림 / 열린 권고에서 메인 라인 차가 빠지면 `margin_s` null 그대로 NO_RISK로 다시 보내고 저장. `Alert.update`의 비교 줄을 빼면 이 테스트가 실패하는 것을 확인했다
  - `AlertApiTest` 키 목록에 `margin_state`(기본 경보 `null`), `AlertRealtimeTest` CANNOT_CLEAR, 장면 테스트 전부 NUMBER
  - vitest: `marginText` 3개, 상태 표 NO_RISK 문구
- 출처: 서지우 지시(필드 이름 예시 포함) → Claude 구현(`Alert.update` 비교, 화면 문구, 둘 다 무한대 처리는 Claude 판단, **서지우 확인 전**)
- 영향도: significant (API 필드 추가, `docs/api/alerts.md`·`interface.md` §4)
- 충돌: 없음. 필드 추가라 이전 응답을 읽는 쪽(성재원 님 PR #20 `mappers.js`)은 깨지지 않는다. `margin_state`를 쓰려면 그쪽도 고쳐야 한다(알림 필요)

## D-063 정지 권고 장면 파일과 백엔드 재생 테스트

- 날짜: 2026-11-16
- 선택
  - 장면 파일은 `docs/design/fixtures/line-stop-risk.jsonl`(재생기 시나리오 형식). 재생기와 백엔드 테스트가 같은 파일을 쓰므로 공유 fixture 폴더에 둔다(서지우 지시)
  - 숫자는 기준정보 JSON 값으로 계산했다(택트 124, BF 2칸, BF까지 S1 북쪽 94초·대기 장소 18초, 주의 124·정지 0·해제 154, 해제 유지 10초). 초마다 여유와 되어야 하는 것을 파일 머리말 표에 적었다
  - 장면 1: 4초 M5 START, 10초 BF 2/2 → WARNING(여유 24), 35초 CRITICAL(−1). 장면 2: 40초 가까운 AGV → WARNING(70), 45초 BF 1/2 → 189, 50초 떨어짐(108), 52초 다시 182 → 62초 CLEARED. 55초에 해제되면 다시 세기가 안 된 것이다
  - 백엔드 `LineStopRiskScenarioTest`: 실제 M8(`TrackingService`) + 알림 통로 + M9(`AlertService`) + 실제 기준정보 JSON을 가짜 시계로 매초 돌리고, `/topic/alerts` 채널로 보낸 것을 모은다. 70초를 기다리지 않는다. 브로커·STOMP 전달은 `AlertRealtimeTest`가 따로 본다
  - 테스트용 재생기 `ScenarioPlayer`(tracking/support): replay.py와 같게 fixture + `set`, `{yymmdd}`, 새 `msg_id`·`ts`, AGV `headerId`·UTC `timestamp`, 상태 토픽 1초 재전송. 정수 초만, `resend`·`mute`는 지원하지 않는다(쓰는 장면이 생기면 더한다)
- 근거: 실패 먼저 확인(장면 파일 없음: Python setUpClass 오류, Java `NoSuchFileException`) → 통과. 50초 줄을 빼면 Java 테스트가 55초 CLEARED로 실패하는 것을 확인했다. 직접 확인(plan 진행 기록)에서도 같은 순서가 나왔다
- 출처: 서지우 지시 → Claude 구현
- 영향도: local (테스트·문서)
- 충돌: 없음

## D-064 쉬는 AGV 판단을 orderId가 아니라 nodeStates·edgeStates·driving·loads로

- 날짜: 2026-11-16
- 문제: `AgvPositionEtaSource`는 `orderId`가 비어 있지 않으면 작업 중으로 셌다. 그런데 VDA 5050은 주문을 끝내거나 취소해도 `orderId`를 남긴다. FMS(PR #17)와 AGV 시뮬레이터(T3-21)도 완료 후 바로 비우지 않는다. 그러면 일을 끝낸 AGV가 영영 바쁜 것으로 보여 정지 권고가 잘못 열린다(쉬는 AGV 없음 → CANNOT_CLEAR)
- 선택
  - **작업 중 = `nodeStates`·`edgeStates`가 남아 있음, 또는 `driving` true, 또는 `loads`가 있음.** `orderId`는 보지 않는다
  - M8은 `nodeStates`를 저장하지 않았다(D-023에서 무시). `AgvStateMessage`에 `nodeStates`·`edgeStates`를 더하고, `AgvStatus`·`AgvResponse`에 **남은 노드·엣지 수**(`remaining_nodes`·`remaining_edges`)를 둔다. 목록 내용은 담지 않는다(판단에는 개수만 필요)
  - 필드가 없는 메시지는 지금은 거부하지 않는다(다른 송신 쪽이 깨지지 않게). 대신 남은 수를 "모름"(null)으로 두고 **쉬는 AGV로 세지 않는다**(정지 권고에서 위험 쪽으로 본다). 요약에 "작업 여부 모름 N대"로 나온다. 단, 주행 중이거나 짐이 있으면 모름이어도 작업 중이다
  - **DB에는 저장하지 않는다**(V2 `agv_state`에 열이 없고, 마이그레이션은 AI가 직접 바꾸지 않는다 §10). 재시작 복구 뒤 다음 state(1초 안)를 받을 때까지는 모름이다. 이 동안 권고가 잘못 열리는 것은 D-065로 막는다
  - ~~V4 변경안~~ **만들지 않는다(11/16 서지우 결정).** 성원 님 투입 계획 표가 V4를 쓰기로 해서 번호가 겹치고, 마이그레이션 없이 D-065로 푼다
  - 장면 파일의 AGV state에 `nodeStates`·`edgeStates`를 모두 직접 적는다. 끝낸 AGV에 `orderId`를 남겨 새 기준을 쓰게 했다(0초 B01, 40·52초 B03). 장면 결과(10초 WARNING → 35초 CRITICAL → 40초 WARNING → 62초 CLEARED)는 그대로다
- 위치 확인(보고만): 차체 네트워크의 대기(park 1)·충전(charge 2)·도킹(dock 6) 노드는 모두 스테이션이고 BF까지 거리표가 있다(D_BF는 0초). **통로 노드(aisle 9개, `V_*`)는 스테이션이 아니다.** 주문을 취소해 통로에 선 쉬는 AGV는 "위치 모름"이 된다
- 제안(구현 안 함): 노드 그래프 거리. `edges.json`(length_m, direction)으로 `lastNodeId` → `D_BF` 최단 경로(다익스트라)를 구하고 빈 차 속도 1.2 m/s로 나눈다. 통로 노드도 계산되고, 스테이션 값은 `route_matrix`와 비교해 검증할 수 있다. 주행 중 AGV의 남은 경로(`nodeStates`)로 "작업 끝 + 복귀 시간"까지 계산하면 FMS `eta_s`가 없을 때의 근사가 된다
- 근거: 실패 먼저 확인(컴파일 오류: `AgvStatus` 생성자, `remainingNodes()` 없음) → 통과
  - `AgvPositionEtaSourceTest` 7개: 끝낸 뒤 orderId가 남아도 쉼(먼저 쓴 테스트) / nodeStates 남음 / edgeStates만 남음 / 주행 중 / 짐 / 모름은 안 셈 / 가장 가까운 쉬는 AGV
  - `AgvTrackingTest` 3개: 개수 저장 / fixture(orderId 남고 빈 배열) → 0 / 필드 없음 → null
  - API 상세에 `remaining_nodes`·`remaining_edges`, PostgreSQL 저장소: 저장 후 복구하면 null
  - 판정 줄을 예전 기준(orderId)으로 되돌리면 장면 테스트와 새 테스트 2개가 실패하는 것을 확인했다
- 출처: 서지우 지시(기준, 남은 노드 수, 먼저 쓸 테스트) → Claude 구현. 모름 처리(쉬지 않음), DB 미저장, edgeStates도 개수로 둔 것은 Claude 제안 → **서지우 승인(11/16)**
- 영향도: significant (M8 메시지·API 필드 추가, 정지 권고 결과가 바뀔 수 있음)
- 충돌: D-023("nodeStates 무시")을 일부 바꾼다. 송신 쪽(FMS PR #17, AGV 시뮬레이터 T3-21)은 주문을 끝내면 `nodeStates`·`edgeStates`를 빈 배열로 보내야 한다(계약 3.9에 적음, 알림 필요)

## D-065 재시작 직후에는 차체 AGV state를 한 번씩 받을 때까지 정지 권고를 판정하지 않는다

- 날짜: 2026-11-16
- 문제: 남은 노드·엣지 수는 DB에 저장하지 않는다(D-064). 재시작하면 복구한 AGV는 모두 "작업 여부 모름"이라 쉬는 AGV로 세지 않는다. 그 상태에서 BF가 차 있고 메인 라인에 차가 있으면 "쉬는 AGV 없음 → CANNOT_CLEAR"로 권고가 잘못 열리거나, 복구된 WARNING이 CRITICAL로 잘못 오른다
- 검토한 옵션
  1. V4 마이그레이션으로 남은 수를 저장: 성원 님 투입 계획 표가 V4를 쓰기로 해서 번호가 겹친다. 저장해도 재시작 전 값이라 그 사이 AGV가 일을 끝냈는지는 모른다
  2. **복구 뒤 차체 AGV마다 실시간 state를 한 번 받을 때까지 판정하지 않음**: 마이그레이션이 필요 없고, 판정은 늘 지금 값으로 한다. state는 1초마다 오므로 보통 1초 안에 끝난다
- 선택: 2 (서지우 지시)
  - `AgvWarmup`(alert/service): `AlertService.restore()`(서버 시작) 때 차체 AGV 전부(기준정보 AGV 시트 "차체")를 기다림 목록에 넣는다. M8 알림 통로로 AGV 알림이 오고 그 AGV가 통신 정상이면 받은 것으로 뺀다(통신 끊김으로 바뀐 알림은 치지 않는다. M8 복구는 알림을 보내지 않는다, D-044)
  - 목록이 비거나 **운영 기준 "통신 끊김 판정 시간"(5초)**이 지나면 판정을 시작한다(영원히 막히지 않게). 안 온 AGV 이름을 경고 로그로 남긴다. 그 AGV는 M8이 곧 통신 끊김으로 바꾸므로 쉬는 AGV로 세지 않는다
  - 기다리는 동안 정지 권고는 **열지도, 바꾸지도, 해제하지도 않는다**(복구된 권고는 그대로 둔다). 기본 경보(EQUIP_FAULT, COMM_LOST 등)는 막지 않는다. 검사 라인 대기 권고(자리만, D-060)도 같이 기다린다
  - `restore()`를 부르지 않은 서비스(단위 테스트, 장면 재생 테스트)는 처음부터 판정한다
  - `AlertSettings`에 `commLostAfter`(시트 "통신 끊김 판정 시간", M8과 같은 값)를 더했다
  - nodeStates·edgeStates가 없는 state는 지금처럼 받고 "모름"으로 둔다. 대신 M8이 거부 수처럼 개수(`missingNodeStatesCount`)를 세고, AGV마다 처음 한 번 경고 로그를 남긴다(1초마다 오므로 매번 남기지 않는다)
- 근거
  - 실패 먼저 확인: 기다림 없이 돌리면 `AlertServiceTest` 3개 실패(복구 직후 권고 열림, 한 AGV가 안 온 4초에 열림, 통신 끊김 알림을 받은 것으로 침)
  - 테스트 5개(복구 직후 안 열림 / 4대 받으면 바로 판정 / 한 대가 안 오면 5초 뒤 판정 / 끊김 알림은 안 침 / 기본 경보는 막지 않음), M8 개수 2개, 기준값 1개
  - 기존 테스트 2개 수정: `AlertServiceTest` 재시작 복구 테스트는 1초 → 5초 뒤 판정(1초면 기다림 때문에 아무 계산도 안 해 테스트가 빈 검사가 된다). `AlertRealtimeTest`는 AGV state를 보내지 않는 장면이라 대기 5초 → 10초(실제로 5.0초 걸림 = 기다림이 Spring 앱에서 동작)
  - 직접 확인(plan 진행 기록): 재생을 멈춘 채 재시작 → AGV state가 없던 5초 동안 복구된 WARNING(여유 114)이 그대로 → 재생 시작 1초 뒤 "모두 받아 판정 시작" → WARNING 106(NUMBER, 계산 124 + 0 − 18과 같음)
- 출처: 서지우 지시(방식, 5초, 기본 경보 제외, 개수와 로그) → Claude 구현(기다리는 동안 갱신·해제도 안 함, 검사 라인도 같이 기다림은 Claude 판단, **서지우 확인 전**)
- 영향도: significant (재시작 뒤 최대 5초 동안 정지 권고가 나오지 않는다)
- 충돌: D-064의 V4 변경안을 대신한다

---

아래 D-066~D-069는 FMS task 수신 결정이다(Jira T3-26, 브랜치 `feat/T3-26-fms-task`). 응답 모양은 `docs/api/tracking.md` "task", 계획은 `docs/plan/T3-26.md`. PLANNED 처리·V5 승인·보관 시간 결정 요청은 서지우 지시, 세부는 Claude가 정했고 **서지우 확인 전**이다.

## D-066 task는 어느 상태로 처음 와도 새로 만든다 (PLANNED를 가정하지 않는다)

- 날짜: 2026-11-16
- 문제: 통합 시험에서 FMS가 계획 발행 뒤 `fms/task`에 `PLANNED` task를 발행하지 않았다. OnTrack이 "PLANNED로 만들고 그 뒤 상태를 바꾼다"고 짜면, 첫 메시지(`ASSIGNED` 등)를 잃는다. 또 공통 코드 시트의 첫 상태는 `REQUESTED`인데 계약 3.7과 FMS는 `PLANNED`다
- 선택
  - **처음 보는 `task_id`는 상태와 관계없이 새 task로 만든다.** 그 뒤에는 `revision`이 더 클 때만 반영한다(같거나 작으면 `STALE`, 상태·알림 없음)
  - 상태 검사는 시트 10개 + `PLANNED`(11개)를 받는다. 어느 쪽으로 맞출지는 확인 필요
  - `revision`을 필수로 받는다(없으면 `MISSING_FIELD`). 계약 3.7 예시와 fixture(`fms-task.json`)에 FMS가 이미 보내는 `plan_seq`·`spec`·`leg`·`block_cause`·`revision`을 더했다(필드 추가라 v1)
  - 배정(`fms/assignment`)은 task와 따로 둔다. FMS는 배정을 task보다 **먼저** 발행한다(`FmsMqttHandler.afterChange`: assignment → task). task가 없으면 저장만 하고 알리지 않으며, task가 오면 붙여서 보낸다. 배정 순서는 `ts`로 본다(더 옛 시각이 늦게 오면 `STALE`)
- 근거: 테스트 `PLANNED_없이_ASSIGNED로_처음_와도_새_task로_만든다`, `revision이_더_작은_옛_상태가_늦게_와도_되돌리지_않는다`, `assignment가_task보다_먼저_와도_잃지_않고_task가_오면_붙는다`
- 출처: 서지우 지시(통합 시험 결과) → Claude 구현. revision 필수·REQUESTED도 받음은 Claude 판단
- 영향도: significant (계약 3.7 필드 추가, FMS와의 약속)
- 충돌: 없음. **정예림 님 확인 필요:** ① PLANNED task를 발행하지 않는 것이 의도인지 ② `revision`을 모든 `fms/task`에 넣는지 ③ 시트(REQUESTED)와 계약(PLANNED) 중 어느 이름으로 맞출지

## D-067 끝난 task는 30분 동안 메모리에 둔다

- 날짜: 2026-11-16
- 문제: task는 차 한 대에 2건씩 계속 쌓인다(택트 124초 기준 시간당 약 58건, 계산값). 끝난 task(COMPLETED·CANCELLED·FAILED)를 메모리에 얼마나 둘 것인가
- 검토한 옵션
  1. 끝난 뒤 30분(서버가 받은 시각 기준), 1초 판정 타이머가 뺀다
  2. 개수 제한(최근 N건)
  3. 계속 둠(하루 약 1,400건, 계산값)
- 선택: 1 (`TaskTracker.FINISHED_RETENTION`)
  - 30분 = 관제 요원이 "방금 끝난 운반"을 볼 수 있는 시간(가정) + 중복 기억 10분(D-049)보다 길게. 중복 기억이 먼저 사라지면, 늦게 다시 온 옛 메시지가 빠진 task를 되살릴 수 있다
  - task가 끝내 오지 않은 배정도 30분 뒤 뺀다
  - 뺄 때 `/topic/tasks`로 알리지 않는다(화면은 새로 고칠 때 목록에서 없어진다). DB에는 남는다(V5 반영 뒤)
  - 숫자는 코드 상수다. 운영 기준 시트에 행이 없고, `application.yml` 키를 늘리지 않았다
- 근거: 테스트 `끝난_task는_30분_동안_남고_그_뒤_메모리에서_빠진다`(29분 59초 남음, 30분 빠짐, 진행 중 task는 남음, 알림 없음), `task가_끝내_오지_않은_배정도_30분_뒤_빠진다`
- 출처: 서지우 지시(정하라) → Claude 결정(30분)
- 영향도: local
- 충돌: 없음. 남은 것: 화면이 빠진 task를 계속 들고 있을 수 있다(알림이 없어서)

## D-068 task 저장(V5)은 변경안만, 그전에는 메모리로 동작

- 날짜: 2026-11-16
- 문제: task 현재 상태와 이력을 DB에 저장해야 하지만, 마이그레이션은 AI가 직접 반영하지 않는다(AGENTS.md §10)
- 선택
  - 변경안: `docs/plan/T3-26-V5__create_fms_task.sql`. 표 3개 `fms_task`(현재 1행, `UNIQUE (task_id)`), `fms_task_event`(revision마다 1행, `UNIQUE (task_id, revision)`·`UNIQUE (msg_id)`), `fms_task_assignment`(배정 메시지마다 1행, `UNIQUE (msg_id)`). 시간은 `timestamptz`. 배정이 먼저 올 수 있어 외래 키는 걸지 않는다
  - 저장 SQL 계획: `fms_task`는 `ON CONFLICT (task_id) DO UPDATE ... WHERE fms_task.revision < EXCLUDED.revision`(DB에서도 되돌아가지 않음), 이력은 `ON CONFLICT DO NOTHING`
  - 코드는 나눠 둔다: `TrackingRepository`에 `saveTask`·`saveAssignment`·`loadTasks`를 **기본 메서드(아무것도 안 함)**로 더했다. 지금 `JdbcTrackingRepository`는 구현하지 않아 메모리만 쓴다. `restore()`는 이미 `loadTasks`를 부르고(복구 중 알림 없음, D-044), 다시 온 옛 task 메시지는 revision 비교가, 배정은 복구한 msg_id가 막는다
  - 승인 뒤: V5 파일을 migration 폴더로 옮기고, `JdbcTrackingRepository`에 세 메서드를 구현하고, PostgreSQL 테스트(저장 두 번 1행, 옛 revision 저장 안 됨, 복구)를 더한다
- 근거: 복구 경로 테스트 `복구한_task는_알리지_않고_옛_revision은_다시_반영하지_않는다`(가짜 저장소)
- 출처: 서지우 지시 → Claude 구현
- 영향도: significant (DB, 재시작 동작)
- 충돌: 없음. ~~승인 전 한계: 재시작하면 task 목록이 빈 채로 시작한다~~
- → 11/16 서지우 승인. `V5__create_fms_task.sql`로 옮기고(머리 주석만 바꿈), `JdbcTrackingRepository`에 `saveTask`·`saveAssignment`·`loadTasks`를 구현했다
  - 복구 SQL: `fms_task`는 끝나지 않은 것 + `received_at > 지금 − 30분`, 배정은 그 task들 + 30분 안에 받은 배정(task보다 먼저 온 것) 중 task마다 `ts`가 가장 늦은 1건(`DISTINCT ON`)
  - 테스트(실패 먼저 확인: 7개 모두 실패 → 구현 뒤 통과) `JdbcTaskRepositoryTest` 7개: 같은 task 두 번 1줄 / 새 revision 이력(이전 상태) / 옛 revision으로 DB 안 되돌아감 / 배정 먼저·두 번 1줄 / timestamptz 왕복 / 복구 범위 / 재시작 끝까지(알림 0, 옛 task STALE, 배정 DUPLICATE). `FmsTaskMigrationPostgresTest`: V1~V4 DB에 V5만 더함
  - `PlanMigrationPostgresTest`(T3-11 V4 확인)가 "최신까지 반영"이라 V5가 생기자 실패했다(반영 수 4 → 5). 반영 목표를 `"4"`로 고정했다. 검사 내용은 그대로다(조성원 님 알림 필요)
  - `TrackingSubscriptionTest`의 "앱이 뜨면 마이그레이션 전부 반영" 기대값에 `"5"`를 더했다(명세 변경)
  - `gradlew test --rerun` 619개, 실패 0, 건너뜀 25(다른 작업의 PostgreSQL·브로커 통합 테스트, 환경 변수 필요)

## D-069 M9 연결은 다음 작업: FmsEtaSource (계획만)

- 날짜: 2026-11-16
- 문제: 정지 권고의 `ETA_agv→BF`는 지금 AGV 위치 근사(`AgvPositionEtaSource`, D-056)다. FMS task가 들어왔으니 `eta_s`를 쓸 수 있다
- 선택(이번에는 구현하지 않음)
  - `EtaSource` 구현 `FmsEtaSource`: BF(`ST-BF-OUT`)로 오는 차체 AGV task(`leg` 1, 진행 중 상태)의 `eta_s`를 쓴다. task가 오래되었으면(받은 지 오래되어 `eta_s`를 믿을 수 없으면) 기존 근사값(`AgvPositionEtaSource`)을 쓴다. "오래됨" 기준은 그때 정한다
  - 설정 `ontrack.alert.eta-source=position|fms`(기존 `ontrack:` 아래, 기본 `position`)
  - 이번 PR은 `AlertService`의 `TrackingChange` switch에 `TASK -> 무시` 한 줄만 더했다(새 종류라 컴파일에 필요)
- 전제: **FMS가 진행 중에도 `eta_s`를 갱신해야 한다(T3-27).** 지금 FMS는 배정 때 한 번 계산하고 갱신하지 않는다(`FmsMessages` 주석)
- 출처: 서지우 지시
- 영향도: local (계획)
- 충돌: 없음

## D-070 설비 이벤트(equip/{id}/event)는 기록만 하고 설비 상태를 바꾸지 않는다 (T3-47)

- 날짜: 2026-11-17
- 문제: 계약 3.3의 `FAULT`·`RECOVER` 이벤트와 3.1 `status`의 `FAULT`가 둘 다 고장을 알린다. 어느 쪽으로 상태를 바꿀지 정해야 한다
- 선택
  - **설비 상태는 `status`로만 바꾼다.** 이벤트 5종은 기록만 한다(11/17 서지우)
  - 기록은 `EquipReportTracker`가 설비별 최근 20개를 `ts` 순서로 둔다. 늦게 도착한 이벤트도 제자리에 끼운다(계약 3.3 "ts로 시간순 정렬"). `ts`가 같으면 받은 순서
  - 화면: 이벤트를 반영하면 `/topic/equipments`로 설비 1대 전체를 보낸다. 새 채널은 만들지 않는다(계약 4장 "채널 내용 = REST 상세 모양")
  - 응답 필드 `recent_equip_events`(9개 필드, 없는 것은 `null`). 기존 `recent_events`(상태 변화)와 따로 둔다. 이름은 11/17 서지우 확인
- 근거: `EquipEventTrackingTest` `이벤트는_설비_상태를_바꾸지_않는다`, `늦게_도착한_이벤트도_ts_순서로_놓는다`, `최근_이벤트는_20개까지이고_넘으면_오래된_것부터_빠진다`
- 출처: 서지우 결정 → Claude 구현
- 영향도: significant (API 응답 모양)
- 충돌: 없음

## D-071 설비 값(equip/{id}/data)은 DB에 저장하지 않고 마지막 values만 메모리에 둔다 (T3-47)

- 날짜: 2026-11-17
- 문제: data는 설비마다 1초에 한 번 온다. 전부 쌓으면 표가 빨리 커지고, 화면은 최신 값만 쓴다
- 선택
  - 저장하지 않는다. `CurrentStateStore`에 설비별 마지막 `EquipValues`(values + ts)만 둔다. 다음 data가 오면 통째로 바꾼다(이전 키를 남기지 않음)
  - data만으로는 알림을 보내지 않는다. 1초마다 오는 `status`가 `/topic/equipments`로 나갈 때 최신 `values`가 같이 실린다
  - 재시작 직후 `values`는 `null`이다(다음 data까지 약 1초). 통신이 끊겨도 마지막 값은 남고, `values_ts`로 오래된 값인지 본다
  - 검사: `values` 없음·`null` → `MISSING_FIELD`, 빈 `{}` → `INVALID_VALUE`(마지막 값을 빈 값으로 지우지 않게), 값이 객체·배열 → `INVALID_VALUE`. **값 `null`은 "값 모름"으로 받는다**(태그 하나를 못 읽어도 나머지를 잃지 않게, 11/17 서지우). `values`가 객체가 아니면 파싱 단계에서 `MALFORMED`
  - **키는 검사하지 않는다.** 설비마다 키가 다르다(설비 DAS 매핑 `docs/design/das-mapping.md` §8: Q-CV1 `set_hz`·`output_hz`·`output_a`·`run_cmd`·`run`, S1-PLC1 `d200`·`count`). 보낸 순서를 지키려고 `LinkedHashMap` 복사본을 쓴다(`Map.copyOf`는 순서·null을 못 다룸)
- 근거: `EquipDataTrackingTest` 14개, `TrackingQueryApiTest` `상태_메시지_없이_data만_받은_설비도_values가_실린다`
- 출처: 서지우 결정 → Claude 구현
- 영향도: significant (API 응답 모양, 재시작 동작)
- 충돌: 없음

## D-072 설비 이벤트 검사 세부 (T3-47)

- 날짜: 2026-11-17
- 선택
  - 키트 코드: `MasterData`에 `kitCodes`(키트 시트 `kit_code`)를 더했다. 생성자를 부르는 곳이 5곳(main 2, 테스트 3)뿐이라 이번 작업에서 했다. 시트에 없으면 `UNKNOWN_ID`(다른 기준정보 ID와 같은 이유 코드)
  - NG 코드 NG01~NG07은 M8 기준정보에 공통 코드가 없어 `MessageValidator`에 상수로 둔다(운송 작업 상태와 같은 방식)
  - `JUDGMENT`: `OK`인데 `ng_code`가 있으면 `INVALID_VALUE`(어느 쪽이 맞는지 모름)
  - `RECOVER`에 `alarm_code`가 오면 거부하지 않고 버린다(`null`로 기록). 계약상 `null`이지만, 거부하면 복구 이벤트를 잃는다
  - `stock` ≥ 0, `qty` ≥ 1. 같은 msg_id는 `DUPLICATE`
- 근거: `EquipEventTrackingTest` 거부 테스트들
- 출처: T3-47 계획 → Claude 구현(RECOVER는 계획의 제안대로)
- 영향도: local
- 충돌: 없음

## D-073 설비 이벤트 저장 표 V6 `equip_event_message` (T3-47)

- 날짜: 2026-11-17
- 문제: 기존 `equipment_event`(V2)는 상태 변화 이력이라(`from_state`/`to_state` 필수, 상태 값 CHECK) 설비 이벤트를 넣을 수 없다
- 선택
  - 변경안 `docs/plan/T3-47-V6__create_equip_event_message.sql` → 11/17 서지우 승인 → `V6__create_equip_event_message.sql`(머리 주석만 바꿈)
  - 표 1개, 메시지 1건 = 1행. `UNIQUE (msg_id)`, `event_type`·`result`·`qty ≥ 1`·`stock ≥ 0` CHECK, 복구용 인덱스 `(equip_id, ts DESC)`. 외래 키 없음(다른 M8 표와 같음)
  - 저장: `ON CONFLICT (msg_id) DO NOTHING`. 복구: 설비마다 `ts`가 늦은 20개(`row_number()`, D-043과 같은 방식). 복구한 msg_id는 중복 기억에도 넣는다. 복구 중에는 보내지 않는다(D-044)
  - 승인 전에는 `TrackingRepository` 기본 메서드(아무것도 안 함)로 메모리만 썼다(D-068과 같은 방식)
- 근거(실패 먼저 확인: 5개 모두 실패 → 구현 뒤 통과) `JdbcEquipEventRepositoryTest` 5개: 같은 msg_id 두 번 1줄 / 필드 왕복(빈 칸 null) / CHECK가 qty 0을 막음 / 설비별 최근 20개 / 재시작 끝까지(알림 0, values 없음, 같은 msg_id DUPLICATE). `EquipEventMigrationPostgresTest`: V1~V5 DB에 V6만 더함
- 기존 테스트 변경(명세 변경, 약하게 하지 않음)
  - `FmsTaskMigrationPostgresTest`: 두 번째 단계가 "최신까지 반영"이라 V6이 생기자 실패했다(실행 수 1 → 2). 반영 목표를 `"5"`로 고정했다(D-068의 `PlanMigrationPostgresTest`와 같은 처리)
  - `TrackingSubscriptionTest`: 마이그레이션 기대값에 `"6"`, 구독 토픽 6 → 8개
  - `TrackingQueryApiTest`: 설비 응답 키 목록에 `values`·`values_ts`·`recent_equip_events`
  - `MessageCheckTest`: "모르는 토픽" 예시가 `equip/.../data`였다. 이제 받는 토픽이라 계약에 없는 `.../config`로 바꿨다
- 결과: `gradlew test --rerun` 669개, 실패 0, 건너뜀 25(다른 작업의 PostgreSQL·브로커 통합 테스트, 실행 조건 필요)
- 출처: 서지우 승인 → Claude 구현
- 영향도: significant (DB)
- 충돌: 없음

## D-074 키트 재고 `stock`은 음수도 받는다 (T3-47, T3-64)
- 결정: `KIT_CONSUMED`·`KIT_SUPPLIED`의 `stock`에 하한을 두지 않는다. 검사(MessageValidator)의 `stock >= 0`을 빼고, V6의 `ck_equip_event_message_stock`을 지웠다. `qty >= 1`(보충 수량)은 그대로다
- 이유: 시험 정책이 "재고 0이어도 공정을 멈추지 않음"이라 생산 시뮬레이터가 결품이 이어지면 음수 stock을 보낸다(최승재 11/18 요청). 막으면 재고 기록이 끊겨 화면·경보가 틀린다. 0 미만을 결품으로 어떻게 보여 줄지는 프론트와 정한다
- 방법: V6가 아직 main에 반영 전이라 새 마이그레이션(V8 변경안, #72) 대신 V6 파일을 고쳤다(11/18 서지우 승인). #61 브랜치로 로컬 DB를 띄운 적이 있으면 Flyway 체크섬이 달라 DB를 다시 만들어야 한다
- 근거: `EquipEventTrackingTest` 음수 받기 2개(사용 -1, 보충 뒤 -2), `JdbcEquipEventRepositoryTest` 음수 저장·복구 1개. 기존 '음수 거절' 기대 2곳은 계약 변경이라 바꿨다(약하게 한 것 아님). 임시 PostgreSQL 16에서 V1~V6 적용 뒤 stock -3 저장, qty 0 거절 확인. CI backend(`./gradlew test`) 통과
- 출처: 최승재 요청 → 서지우 승인 → Claude 구현
- 영향도: significant (DB)
- 충돌: #72(T3-64)의 V8 변경안이 필요 없어짐

## D-075 AGV 통신 끊김 경보에 끊기기 직전 위치·작업·적재와 현장 확인 안내를 넣는다 (T3-61)
- 날짜: 2026-11-18
- 문제: AGV `COMM_LOST`가 "신호 없음" 한 줄뿐이라 관제 요원이 어디서 무엇을 나르다 끊겼는지 알 수 없었다. `order_id`는 작업을 끝내도 남아 그대로 쓰면 끝난 작업을 운반 중으로 잘못 보인다.
- 선택
  - 응답 모양(`AlertResponse`)·DB는 그대로 두고 `causes` 4줄(`COMM_LOST` 서버 마지막 수신 시각, `AGV_LAST_NODE`, `AGV_TRANSFER`·`AGV_NO_TRANSFER`·`AGV_TASK_UNKNOWN` 중 하나, `AGV_LOAD`)과 `actions` 1줄(`FIELD_CHECK`)로 보탠다. 문구는 `AgvCommLostNotes`(순수 Java)
  - 운반 중 = `order_id`로 찾은 FMS task가 끝나지 않았고, 그 AGV에 배정됐고, `remaining_nodes` ≥ 1. 하나라도 모르거나 맞지 않으면 "확인 불가"(운반 중으로 쓰지 않음)
  - 작업 차체(task `body_no`)와 적재(AGV `loads`)는 나눠 쓴다
  - 시각은 서버 수신 시각(`last_received_at`). AGV 시계(`last_ts`)는 쓰지 않는다
  - 원인·조치는 열 때 한 번 만들고, 열려 있는 동안 바꾸지 않는다(끊긴 뒤 FMS 변경으로 "직전" 정보를 덮어쓰지 않음, 중복 전송 없음). COMM_LOST·WARNING·정상 state로 해제는 그대로
- 근거: `BasicAlertRulesTest` 11개(운반 중, 완료 order_id, task 빠짐, 주문 없음, 노드 다 지남, 위치·작업 모름, 좌표만, 다른 AGV 배정, 차체 모름, 반복·해제, 확인 뒤 반복), `AlertServiceTest` 2개(store에서 task 조회·저장·전송·해제), `AgvCommLostAlertTest`(실제 끊김 판정 → /topic/alerts·REST 상세·목록)
- 출처: T3-61 요청 → Claude 구현
- 영향도: local (API 문구 추가, 모양은 같음)
- 충돌: 없음. D-069(FMS ETA를 정지 권고에 연결)와 별개다. FMS task는 끊김 문구를 만들 때 읽기만 하고, TASK 알림으로 경보를 바꾸지 않는다

## D-076 빈 기준정보로 시작할 때 운영 기준 기본값 (T3-24)
- 결정: 운영 기준 시트에 행이 하나도 없을 때만 `EmptyMasterDataDefaults`의 값(저장소 `settings.json` 11/18 값: 통신 끊김 5초, 정격 택트 124, BF 2칸, 주의 124, 권고 0, 해제 154, 판정 주기 1초, 충전 진입 20%)을 쓴다. 16개 시트가 모두 비면 M8·M9는 빈 구조(설비·AGV·공정 0개, BF 없음)로 뜬다. 일부 시트만 비거나 시트에 행이 빠지면 지금처럼 오류
- 이유: 시연은 빈 공장에서 시작한다(`start-empty`). 지금 코드는 빈 기준정보면 M8·M9가 시작하지 못한다. 새 숫자를 만들지 않으려고 팀이 정한 시트 값을 그대로 쓴다. 빈 상태에는 판정할 설비·AGV·BF가 없어 값이 판정에 쓰이지 않는다
- D-057("숫자는 시트에서만")의 예외: 시트가 통째로 빌 때만. 업로드·적용하면 시트 값으로 바뀐다(M8·M9 재적재)
- 근거: `MasterDataStartEmptyTest`(M8·M9 켜고 빈 시작 → 기본값 → 업로드·적용 → 새 기준정보로 메시지 받음), `MasterDataDbModeStartEmptyTest`, provider·계산기 단위 시험
- 출처: Claude 제안 → 서지우 확인(11/18)
- 영향도: moderate (설정 추가, `enabled=false`일 때 M8이 시작 실패 대신 빈 구조로 뜸)

## D-077 AGV 진행 없음 경보 AGV_STALLED (T3-75)
- 날짜: 2026-11-19 (번호는 머지 직전 확인: #85가 D-076)
- 문제: 11/18 T3-24 시연에서 AGV가 주문을 끝내고 서 있는데(FMS는 TO_PICKUP) 경보가 없었다. 정지 권고는 그 AGV를 쉬는 AGV로 세어 여유를 크게 잡았고, LINE_BLOCKED가 나서야 알았다.
- 선택
  - 후보: 통신 정상 + `driving=false` + 남은 노드를 앎 + `order_id`의 FMS 작업이 이 AGV에 배정 + 상태 `ASSIGNED`·`TO_PICKUP`·`TO_DROPOFF`. 규칙 ① 남은 노드 0(작업 상태 불일치), ② 1 이상(경로 중간 정지, 위치 비교 없음). 같은 규칙·작업·상태가 N초 이어지면 WARNING
  - N = 운영 기준 "AGV 진행 없음 판정 시간"(FMS T3-77과 같은 행). 행이 없으면 기본 20초 + 로그. 기본값은 `MasterDataAlertProvider` 한곳(#85 `EmptyMasterDataDefaults`와 머지 순서에 따라 옮길 수 있음)
  - 진행 없음 AGV는 정지 권고 ETA의 쉬는 AGV에서 빼고, AGV 부족 설명에 적고, 조치는 "AGV 우선 배정" 대신 그 경보의 사람 할 일(FIELD_CHECK·OBSTACLE_CHECK·CALL_FMS)
  - 문구 시각은 "n초째"가 아니라 멈춘 시각(KST). 매초 문구가 바뀌면 `Alert.update`가 매초 저장·전송한다(11/19 서지우)
  - 화면 경과 시간용으로 `alert.since_at timestamptz`(NULL 허용, AGV_STALLED만 값) 컬럼과 응답 필드 `since_at`을 둔다. 재시작 복구·기준정보 반영 뒤에도 정확하다(11/19 서지우). 응답 키가 하나 늘어난다
- 근거: 11/18 T3-24 F 정차 표(계산값, `docs/plan/T3-75.md`): 정상 정차 최대 6.3초, 멈춤 588.6초 이상 → 20초는 정상과 겹치지 않는다. 시험 `AgvStallJudgeTest` 24개, `AlertServiceTest` 4개, `AgvPositionEtaSourceTest` 2개, `LineStopMarginCalculatorTest` 1개, `MasterDataAlertProviderTest` 2개, `JdbcAlertRepositoryTest` 1개(V-파일 반영 뒤 통과)
- 출처: 서지우 결정(11/19) → Claude 구현
- 영향도: significant (DB 제약·컬럼 변경안 `docs/plan/T3-75-migration-proposal.sql`, 응답 필드 추가, 정지 권고 시각이 11/18 측정과 달라질 수 있음)
- 충돌: 원인인 FMS·AGV 시뮬레이터 연동(출발 셀 자동 적재)은 별도. 화면은 T3-76
