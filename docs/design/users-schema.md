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
| role | role | `ADMIN` / `OPERATOR` (예전 값 `USER`, 아래 V2 참고) |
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

ADR-0007(Flyway 채택)에 따른 반영안이다. AGENTS.md §10에 따라 AI는 실제 마이그레이션 폴더와 `build.gradle`을 바꾸지 않았다.
리뷰한 사람이 아래를 반영한다. 반영 전까지는 지금처럼 `users-schema.sql`을 일회용 테스트 DB(compose.test.yml, 통합 테스트)에만 쓴다.

1. **의존성** (`backend/build.gradle`, 이름 확인 필요: 로컬에서 빌드로 검증하지 않음)
   ```gradle
   implementation 'org.springframework.boot:spring-boot-starter-flyway'   // Spring Boot 4의 Flyway 스타터
   runtimeOnly 'org.flywaydb:flyway-database-postgresql'                  // PostgreSQL 지원 모듈
   ```
2. **V1** `backend/src/main/resources/db/migration/V1__create_users.sql` = 이 폴더의 `users-schema.sql` 내용 그대로
   (맨 위 "변경안" 주석만 뺀다). 새 DB는 이것만으로 끝난다.
3. **V2** `V2__rename_user_role_to_operator.sql`: 예전 변경안(역할 `USER`)을 손으로 적용한 DB용. 새 DB에서는 바뀌는 행이 없다.
   ```sql
   ALTER TABLE users DROP CONSTRAINT ck_users_role;
   UPDATE users SET role = 'OPERATOR' WHERE role = 'USER';
   ALTER TABLE users ADD CONSTRAINT ck_users_role CHECK (role IN ('ADMIN', 'OPERATOR'));
   ```
4. **이미 `users` 테이블이 있는 DB**(예전 변경안을 수동 적용한 곳)는 Flyway가 V1을 다시 실행하면 실패한다.
   처음 한 번만 `spring.flyway.baseline-on-migrate=true`, `spring.flyway.baseline-version=1`로 띄우면 V1을 건너뛰고 V2만 실행한다.
   빈 DB에서는 이 설정이 영향을 주지 않는다.

### 기존 DB·계정 데이터 호환

| 대상 | 상태 | 할 일 |
| --- | --- | --- |
| 개발 DB(`compose.yml`의 `db`, 5433) | 이전 확인 때 `users` 없음(읽기 전용 확인, T3-6 작업 중) | V1부터 적용. 반영 전 한 번 더 확인 필요 |
| 일회용 테스트 DB(`compose.test.yml` test-db) | tmpfs. 컨테이너를 처음 띄울 때 `users-schema.sql` 적용 | **예전 CHECK(`USER`)로 떠 있는 컨테이너는 다시 만든다**: `docker compose -f compose.test.yml --profile it down -v` 후 다시 실행 |
| 통합 테스트(`UserPostgresIntegrationTest`) | 실행마다 새 schema에 `users-schema.sql` 적용 | 없음 |
| 예전 변경안을 손으로 적용한 DB | 역할 값 `USER`, CHECK `('ADMIN','USER')` | 위 4번(baseline) + V2. `employee_no`·비밀번호 해시·`created_by` 등 다른 열과 기존 계정은 그대로라 다시 로그인만 하면 된다 |

- 역할 이름 외에 열·제약은 바뀌지 않았다. 앱은 DB 값 `OPERATOR`만 읽는다(`Role.valueOf`): 변환하지 않은 `USER` 행이 있으면 로그인 때 오류가 난다.
