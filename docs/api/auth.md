# 인증·사용자 관리 API (T3-6)

- 인증: Spring Security **HTTP 세션**(쿠키 `JSESSIONID`). JWT 없음.
- 오류 응답은 모두 `{"code": "...", "message": "..."}` 형식이다.
- 사번(`employeeNo`): 정확히 8자리 숫자 **문자열**(앞자리 0 보존).
- 비밀번호: 영문과 숫자를 각각 하나 이상, UTF-8 72바이트 이하(BCrypt 한계). 최소 길이는 미정.

## CSRF (프론트 필수)

변경 요청(POST·PATCH·PUT·DELETE)은 CSRF 토큰이 없으면 `403 FORBIDDEN`이다. **로그인·로그아웃도 포함.**

1. 앱 시작 시 `GET /api/auth/csrf`를 부른다 → `XSRF-TOKEN` 쿠키가 생긴다(응답 `token` = 쿠키 값).
2. 변경 요청마다 `X-XSRF-TOKEN` 헤더에 토큰을 넣는다. axios는 기본 설정으로 `XSRF-TOKEN` 쿠키를 읽어 이 헤더를 붙인다.
3. **로그인하면 토큰이 새로 발급된다**(로그인 응답의 `XSRF-TOKEN` 쿠키). 이후에는 새 값을 쓴다.

## 엔드포인트

| 메서드 | 경로 | 권한 | 성공 |
| --- | --- | --- | --- |
| GET | `/api/auth/csrf` | 누구나 | 200 `{headerName, parameterName, token}` |
| POST | `/api/auth/login` | 누구나 (+CSRF) | 200 `{employeeNo, name, role}` |
| GET | `/api/auth/me` | 로그인 | 200 `{employeeNo, name, role}` |
| POST | `/api/auth/logout` | 누구나 (+CSRF) | 204 (세션 무효화) |
| POST | `/api/admin/users` | ADMIN (+CSRF) | 201 `{employeeNo, name, role:"USER", active:true}` |
| PATCH | `/api/admin/users/{employeeNo}/active` | ADMIN (+CSRF) | 200 `{employeeNo, name, role, active}` |

없는 기능(의도적): 회원가입, 비밀번호 재설정, ADMIN 추가, 역할 변경.

### POST /api/auth/login

```json
{ "employeeNo": "00000001", "password": "admin1234" }
```

- 성공하면 세션 ID가 바뀐다(session fixation 방어). 응답에 비밀번호·해시·내부 id는 없다.
- 없는 사번, 틀린 비밀번호, 비활성 사용자는 **똑같이** `401 INVALID_CREDENTIALS`.
- 사번 형식이 틀리면 `400 VALIDATION_ERROR`.

### POST /api/admin/users

```json
{ "employeeNo": "12345678", "name": "홍길동", "password": "user1234" }
```

- 역할은 항상 USER(`role`을 보내도 무시). `createdBy`에 요청한 ADMIN의 id가 저장된다.
- 이미 있는 사번이면 `409 USER_ALREADY_EXISTS`(기존 계정은 그대로).

### PATCH /api/admin/users/{employeeNo}/active

```json
{ "active": false }
```

- USER만 바꿀 수 있다. ADMIN이면 `403 ADMIN_OPERATION_NOT_ALLOWED`. 없는 사번은 `404 USER_NOT_FOUND`.

## 오류 코드

| code | HTTP | 언제 |
| --- | --- | --- |
| VALIDATION_ERROR | 400 | 요청 값 형식 오류, 읽을 수 없는 JSON |
| INVALID_CREDENTIALS | 401 | 로그인 실패(이유는 구분하지 않음) |
| UNAUTHORIZED | 401 | 로그인하지 않음 |
| FORBIDDEN | 403 | 권한 없음, CSRF 토큰 없음·불일치 |
| ADMIN_OPERATION_NOT_ALLOWED | 403 | ADMIN 계정 대상 작업 |
| USER_NOT_FOUND | 404 | 대상 사번 없음 |
| USER_ALREADY_EXISTS | 409 | 사번 중복 |
| NOT_FOUND / METHOD_NOT_ALLOWED | 404 / 405 | 없는 주소 / 지원하지 않는 메서드 |
| INTERNAL_ERROR | 500 | 그 밖의 서버 오류(상세는 서버 로그에만) |

## 최초 관리자 (bootstrap)

환경 변수 `BOOTSTRAP_ADMIN_EMPLOYEE_NO`, `BOOTSTRAP_ADMIN_NAME`, `BOOTSTRAP_ADMIN_PASSWORD`.

- ADMIN이 없을 때만 1명 만든다. 이미 있으면 아무것도 바꾸지 않는다(비밀번호 덮어쓰기 없음).
- 세 값이 모두 없으면 만들지 않고 경고만 남긴다. 일부만 있거나 규칙에 안 맞으면 시작을 멈춘다.
- ADMIN이 2명 이상이면 자동으로 고치지 않고 시작을 멈춘다.
- 로그에는 사번 끝 2자리만 남는다(`******01`). 비밀번호는 남지 않는다.
- **Docker(`--profile app`)로 실행할 때:** 현재 `compose.yml`의 backend `environment`에 이 세 변수가 없다.
  사람 리뷰 후 아래를 추가해야 컨테이너에 전달된다(AGENTS.md §10, AI가 직접 고치지 않음).
  ```yaml
      BOOTSTRAP_ADMIN_EMPLOYEE_NO: ${BOOTSTRAP_ADMIN_EMPLOYEE_NO:-}
      BOOTSTRAP_ADMIN_NAME: ${BOOTSTRAP_ADMIN_NAME:-}
      BOOTSTRAP_ADMIN_PASSWORD: ${BOOTSTRAP_ADMIN_PASSWORD:-}
  ```

스키마: `docs/design/users-schema.md` (제안).
