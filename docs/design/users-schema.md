# users 테이블 스키마 (제안)

- 상태: **제안 — 사람 리뷰 후 반영** (AGENTS.md §6, §10). AI는 마이그레이션 파일을 만들지 않았다.
- 이슈: T3-6
- 코드 계약: `backend/.../user/repository/JdbcUserRepository.java`가 아래 컬럼 이름·타입을 전제로 한다.
- 현재 저장소에 마이그레이션 도구가 없다(ADR-0001 "Flyway 여부 TBD"). 반영 방법은 팀이 정한다(아래 "반영 방법").

## DDL

원본: **`docs/design/users-schema.sql`** (이 파일 하나만 고친다. 문서에 DDL을 따로 복사하지 않는다).

- 테이블 `users` 1개와 인덱스 `uq_users_single_admin` 1개. AGV·생산·설비 테이블은 없다.
- 제약: 사번 UNIQUE·8자리 숫자 CHECK, 역할 `ADMIN`/`USER` CHECK, ADMIN 비활성화 금지 CHECK, ADMIN 1명(부분 UNIQUE 인덱스).

## 컬럼 ↔ 코드

| 컬럼 | `User` 필드 | 비고 |
| --- | --- | --- |
| id | id | 내부 대리키. API 응답에 넣지 않는다 |
| employee_no | employeeNo | 문자열. 숫자 타입 금지(앞자리 0) |
| password_hash | passwordHash | API 응답·로그에 넣지 않는다(`User.toString()`도 숨김) |
| name | name | |
| role | role | `ADMIN` / `USER` |
| active | active | false면 로그인 불가 |
| created_by / updated_by | createdBy / updatedBy | 처리한 ADMIN의 id |
| created_at / updated_at / last_login_at | 같은 이름(camelCase) | `timestamptz` (AGENTS.md §6). 화면에서만 KST로 바꾼다 |

## 앱이 쓰는 SQL (전부 파라미터 바인딩)

| 용도 | SQL 요지 |
| --- | --- |
| 사번으로 조회 | `SELECT ... FROM users WHERE employee_no = ?` |
| ADMIN 수 / USER 수(목록 건수) | `SELECT count(*) FROM users WHERE role = ?` |
| USER 목록(페이지) | `SELECT employee_no, name, active, created_at, last_login_at FROM users WHERE role = ? ORDER BY employee_no LIMIT ? OFFSET ?` |
| 생성(중복 무시) | `INSERT ... ON CONFLICT (employee_no) DO NOTHING RETURNING ...` |
| 마지막 로그인 | `UPDATE users SET last_login_at = now() WHERE id = ?` |
| 활성화 변경 | `UPDATE users SET active = ?, updated_by = ?, updated_at = now() WHERE id = ? AND role = 'USER' RETURNING ...` |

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
    최초 ADMIN 등록 → 로그인 → USER 발급 → 비활성화·재활성화 → DB 제약을 확인한다(끝나면 schema 삭제).
    `T3_IT_DB_URL`이 없으면 건너뛰고, 프로젝트 DB 포트(5433)를 가리키면 실행을 거부한다.
  - 백엔드 jar를 붙여 curl로 로그인·계정 발급·비활성화 흐름을 확인했다.
- 프로젝트 DB(`db-data` 볼륨)에는 반영하지 않았다. 읽기 전용으로 접속만 확인: PostgreSQL 17.12, `team3`/`team3`, `users` 없음.
