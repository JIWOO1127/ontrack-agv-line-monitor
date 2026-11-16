-- users 테이블 스키마 변경안 (T3-6) — 사람 리뷰 후 반영 (AGENTS.md §6, §10)
-- 이 파일은 마이그레이션이 아니다. 반영 방법(Flyway 도입 또는 수동 적용)은 docs/design/users-schema.md 참고.
-- 백엔드 통합 테스트(UserPostgresIntegrationTest)가 일회용 DB의 별도 schema에 이 파일을 그대로 실행해 검증한다.
-- 테이블 이름에 schema를 붙이지 않는다(search_path를 따름).

CREATE TABLE users (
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
    -- 역할 2개(interface.md §5). 예전 값 'USER'는 'OPERATOR'로 바뀌었다(기존 DB 변환: users-schema.md).
    CONSTRAINT ck_users_role CHECK (role IN ('ADMIN', 'OPERATOR')),
    -- ADMIN은 비활성화할 수 없다(앱 규칙을 DB에서도 한 번 더).
    CONSTRAINT ck_users_admin_active CHECK (role <> 'ADMIN' OR active)
);

-- 최상위 관리자는 정확히 1명: ADMIN 행이 2개가 되는 INSERT/UPDATE를 DB가 거부한다.
-- (bootstrap을 여러 인스턴스가 동시에 실행해도 ADMIN이 2명이 되지 않는다.)
CREATE UNIQUE INDEX uq_users_single_admin ON users (role) WHERE role = 'ADMIN';
