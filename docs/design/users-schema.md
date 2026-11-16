# users 테이블 스키마 (제안)

- 상태: **제안 — 사람 리뷰 후 반영** (AGENTS.md §6, §10). AI는 마이그레이션 파일을 만들지 않았다.
- 이슈: T3-6
- 코드 계약: `backend/.../user/repository/JdbcUserRepository.java`가 아래 컬럼 이름·타입을 전제로 한다.
- 현재 저장소에 마이그레이션 도구가 없다(ADR-0001 "Flyway 여부 TBD"). 반영 방법은 팀이 정한다(아래 "반영 방법").

## DDL

원본: **`docs/design/users-schema.sql`** (이 파일 하나만 고친다. 문서에 DDL을 따로 복사하지 않는다).

- 테이블 `users` 1개와 인덱스 `uq_users_single_admin` 1개. AGV·생산·설비 테이블은 없다.
- 제약: 사번 UNIQUE·8자리 숫자 CHECK, 역할 `ADMIN`/`OPERATOR` CHECK, ADMIN 비활성화 금지 CHECK, ADMIN 1명(부분 UNIQUE 인덱스).

## 컬럼 ↔ 코드

| 컬럼 | `User` 필드 | 비고 |
| --- | --- | --- |
| id | id | 내부 대리키. API 응답에 넣지 않는다 |
| employee_no | employeeNo (JSON `employee_no`) | 문자열. 숫자 타입 금지(앞자리 0) |
| password_hash | passwordHash | API 응답·로그에 넣지 않는다(`User.toString()`도 숨김) |
| name | name | |
| role | role | `ADMIN` / `OPERATOR` (예전 값 `USER`는 V1 후보가 `OPERATOR`로 바꾼다) |
| active | active | false면 로그인 불가 |
| created_by / updated_by | createdBy / updatedBy | 처리한 ADMIN의 id |
| created_at / updated_at / last_login_at | 같은 이름(camelCase) | `timestamptz` (AGENTS.md §6). 화면에서만 KST로 바꾼다 |

## 앱이 쓰는 SQL (전부 파라미터 바인딩)

| 용도 | SQL 요지 |
| --- | --- |
| 사번으로 조회 | `SELECT ... FROM users WHERE employee_no = ?` |
| ADMIN 수 / OPERATOR 수(목록 건수) | `SELECT count(*) FROM users WHERE role = ?` |
| OPERATOR 목록(페이지) | `SELECT employee_no, name, active, created_at, last_login_at FROM users WHERE role = ? ORDER BY employee_no LIMIT ? OFFSET ?` |
| 생성(중복 무시) | `INSERT ... ON CONFLICT (employee_no) DO NOTHING RETURNING ...` |
| 마지막 로그인 | `UPDATE users SET last_login_at = now() WHERE id = ?` |
| 활성화 변경 | `UPDATE users SET active = ?, updated_by = ?, updated_at = now() WHERE id = ? AND role = ? RETURNING ...` |

## 반영 방법 (팀 결정 필요)

1. **마이그레이션 도구 도입(권장):** Flyway를 쓰기로 하면 `backend/src/main/resources/db/migration/V1__create_users.sql`에 위 DDL을 둔다.
   `build.gradle` 의존성 추가가 필요하므로 사람 리뷰 대상이다(AGENTS.md §10).
2. **수동 적용(임시):** `docker compose up -d db` 후 사람이 한 번 실행한다.
   `docker compose exec -T db psql -U team3 -d team3 < docs/design/users-schema.sql` (PowerShell: `Get-Content docs/design/users-schema.sql | docker compose exec -T db psql -U team3 -d team3`)

**주의:** 반영 전에는 앱이 시작할 때 최초 관리자 확인(`SELECT count(*) FROM users ...`)이 실패해 **백엔드가 뜨지 않는다.**
이 PR은 스키마 반영과 함께 머지해야 한다.

## 확인한 방법

- 일회용 테스트 환경 `compose.test.yml`(docs/test-env.md)의 `test-db`가 시작할 때 이 SQL 파일을 자동 실행한다(개발 DB에는 적용하지 않음).

- 일회용 PostgreSQL 17 컨테이너(프로젝트 DB·볼륨과 별개, 확인 후 삭제)에서:
  - `UserPostgresIntegrationTest`가 실행할 때마다 새 schema(`it_...`)를 만들어 `users-schema.sql`을 실행하고, 실제 JDBC·Security로
    최초 ADMIN 등록 → 로그인 → OPERATOR 발급 → 비활성화·재활성화 → DB 제약을 확인한다(끝나면 schema 삭제).
    `T3_IT_DB_URL`이 없으면 건너뛰고, 프로젝트 DB 포트(5433)를 가리키면 실행을 거부한다.
  - 백엔드 jar를 붙여 curl로 로그인·계정 발급·비활성화 흐름을 확인했다.
- 프로젝트 DB(`db-data` 볼륨)에는 반영하지 않았다. 읽기 전용으로 접속만 확인: PostgreSQL 17.12, `team3`/`team3`, `users` 없음.

## Flyway 마이그레이션 변경안 (사람 리뷰 대상, 아직 반영하지 않음)

ADR-0007(Flyway 채택)에 따른 반영안이다(T3-11에서 정리). AGENTS.md §10에 따라 AI는 실제 마이그레이션 폴더와 `build.gradle`을 바꾸지 않았다.
리뷰한 사람이 아래를 반영한다. 반영 전까지는 `users-schema.sql`을 일회용 테스트 DB(compose.test.yml, 통합 테스트)에만 쓴다.
**V2는 T3-8(tracking) 테이블용으로 남겨 둔다.** users는 V1 하나로 끝낸다.

1. **의존성** (`backend/build.gradle`, 이름 확인 필요: 로컬 캐시에 없어 빌드로 검증하지 않음)
   ```gradle
   implementation 'org.springframework.boot:spring-boot-starter-flyway'   // Spring Boot 4의 Flyway 스타터
   runtimeOnly 'org.flywaydb:flyway-database-postgresql'                  // PostgreSQL 지원 모듈
   ```
   이유: ADR-0007 채택, 앱이 시작할 때 users 테이블을 버전 파일로 만든다(지금은 사람이 손으로 만들어야 백엔드가 시작한다).
2. **V1** `backend/src/main/resources/db/migration/V1__create_users.sql` = `users-schema.sql` 내용 그대로(맨 위 주석 블록만 뺀다).
   - 빈 DB: 테이블·제약·인덱스를 만든다.
   - 예전 변경안(역할 `USER`)을 손으로 적용한 DB: `IF NOT EXISTS`로 테이블을 건드리지 않고, 역할 CHECK를 바꾼 뒤 `USER` 행을 `OPERATOR`로 바꾼다. 다른 열과 계정은 그대로다.
   - 같은 파일을 여러 번 실행해도 결과가 같다.
3. **이미 `users`가 있고 Flyway 이력 표가 없는 DB**: Flyway는 비어 있지 않은 schema를 처음 만나면 멈춘다.
   그 DB만 처음 한 번 `spring.flyway.baseline-on-migrate=true`, `spring.flyway.baseline-version=0`으로 띄워 V1을 실행하게 한다.
   (Flyway 설정 동작은 의존성이 없어 실제로 실행해 보지 않았다. 반영할 때 확인 필요.)

### 기존 DB·계정 데이터 호환

| 대상 | 상태 | 할 일 |
| --- | --- | --- |
| 개발 DB(`compose.yml`의 `db`, 5433) | T3-6 작업 중 읽기 전용 확인 때 `users` 없음 | V1부터 적용. 반영 전 한 번 더 확인 필요 |
| 일회용 테스트 DB(`compose.test.yml` test-db) | tmpfs. 컨테이너를 처음 띄울 때 `users-schema.sql` 적용 | 예전 CHECK(`USER`)로 떠 있으면 다시 만든다: `docker compose -f compose.test.yml --profile it down -v` |
| 통합 테스트 | 실행마다 새 schema에 `users-schema.sql` 적용 | 없음 |
| 예전 변경안을 손으로 적용한 DB | 역할 값 `USER`, CHECK `('ADMIN','USER')` | 위 3번(baseline 0) + V1. 계정·비밀번호 해시·비활성 상태·`created_by`·시각은 그대로, 역할만 `OPERATOR` |

- 변환하지 않은 `USER` 행이 있으면 앱이 그 계정을 읽지 못한다(`Role.valueOf` 실패 → 로그인 500). V1 후보가 이 경우를 고친다.
- 확인: `UsersSchemaMigrationPostgresTest`(일회용 PostgreSQL 17, 빈 DB 두 번 적용·예전 DB 변환·제약 5종). 실행:
  `docker compose -f compose.test.yml run --rm it sh -c "./gradlew --no-daemon test --rerun --tests '*UsersSchemaMigrationPostgresTest' --tests '*UserPostgresIntegrationTest'"`
  (`compose.test.yml`의 `it` 기본 명령은 `UserPostgresIntegrationTest`만 돈다. 새 테스트를 넣을지는 인프라 리뷰 항목.)
