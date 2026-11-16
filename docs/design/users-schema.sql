-- users 테이블 스키마 변경안 (T3-6, T3-11) — 사람 리뷰 후 반영 (AGENTS.md §6, §10)
-- Flyway V1 후보: 리뷰한 사람이 backend/src/main/resources/db/migration/V1__create_users.sql 로 옮긴다(이 주석 블록만 뺀다).
-- 같은 파일을 빈 DB와 예전 변경안(역할 'USER')을 손으로 적용한 DB에 모두 쓸 수 있다. 여러 번 실행해도 결과가 같다.
-- 반영 방법·기존 DB 호환: docs/design/users-schema.md. 일회용 DB 검증: UserPostgresIntegrationTest, UsersSchemaMigrationPostgresTest.
-- 테이블 이름에 schema를 붙이지 않는다(search_path를 따름).

CREATE TABLE IF NOT EXISTS users (
    id            bigint       GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    employee_no   varchar(8)   NOT NULL,
    password_hash varchar(100) NOT NULL,              -- BCrypt 해시(60자). 평문 비밀번호는 저장하지 않는다.
    name          varchar(50)  NOT NULL,
    role          varchar(10)  NOT NULL,
    active        boolean      NOT NULL DEFAULT true,
    created_by    bigint       NULL REFERENCES users (id),  -- 만든 ADMIN의 id. bootstrap ADMIN은 NULL
    created_at    timestamptz  NOT NULL DEFAULT now(),
    updated_by    bigint       NULL REFERENCES users (id),
    updated_at    timestamptz  NOT NULL DEFAULT now(),
    last_login_at timestamptz  NULL,

    -- 대리키(id)를 쓰므로 자연키(사번)에 UNIQUE (AGENTS.md §6). 앱은 ON CONFLICT (employee_no) DO NOTHING으로 중복 생성을 막는다.
    CONSTRAINT uq_users_employee_no UNIQUE (employee_no),
    -- 사번: 정확히 8자리 숫자 문자열(앞자리 0 보존).
    CONSTRAINT ck_users_employee_no CHECK (employee_no ~ '^[0-9]{8}$'),
    -- 역할 2개(interface.md §5). 아래에서 한 번 더 지우고 다시 만든다(예전 DB 호환).
    CONSTRAINT ck_users_role CHECK (role IN ('ADMIN', 'OPERATOR')),
    -- ADMIN은 비활성화할 수 없다(앱 규칙을 DB에서도 한 번 더).
    CONSTRAINT ck_users_admin_active CHECK (role <> 'ADMIN' OR active)
);

-- 최상위 관리자는 정확히 1명: ADMIN 행이 2개가 되는 INSERT/UPDATE를 DB가 거부한다.
-- (bootstrap을 여러 인스턴스가 동시에 실행해도 ADMIN이 2명이 되지 않는다.)
CREATE UNIQUE INDEX IF NOT EXISTS uq_users_single_admin ON users (role) WHERE role = 'ADMIN';

-- 예전 변경안(역할 'USER')을 손으로 적용한 DB 호환: 계정은 그대로 두고 역할 이름만 바꾼다(11/16 결정 USER → OPERATOR).
-- 새 DB에서는 바뀌는 행이 없다. 제약을 먼저 빼야 'OPERATOR'로 바꿀 수 있다.
ALTER TABLE users DROP CONSTRAINT IF EXISTS ck_users_role;
UPDATE users SET role = 'OPERATOR' WHERE role = 'USER';
ALTER TABLE users ADD CONSTRAINT ck_users_role CHECK (role IN ('ADMIN', 'OPERATOR'));
