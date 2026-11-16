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
| POST | `/api/auth/login` | 누구나 (+CSRF) | 200 `{employeeNo, name, role}` (ADMIN은 활성 세션 1개) |
| GET | `/api/auth/me` | 로그인 | 200 `{employeeNo, name, role}` |
| GET | `/api/auth/events` | 로그인 | 200 `text/event-stream` (세션 상태 통지) |
| POST | `/api/auth/logout` | 누구나 (+CSRF) | 204 (세션 무효화) |
| GET | `/api/admin/users?page=0&size=20` | ADMIN | 200 `{items, page, size, totalElements, totalPages}` |
| POST | `/api/admin/users` | ADMIN (+CSRF) | 201 `{employeeNo, name, role:"USER", active:true}` |
| PATCH | `/api/admin/users/{employeeNo}/active` | ADMIN (+CSRF) | 200 `{employeeNo, name, role, active}` |

없는 기능(의도적): 회원가입, 비밀번호 재설정, ADMIN 추가, 역할 변경.

### POST /api/auth/login

```json
{ "employeeNo": "00000001", "password": "admin1234" }
```

- 성공하면 세션 ID가 바뀐다(session fixation 방어). 응답에 비밀번호·해시·내부 id는 없다.
- 없는 사번, 틀린 비밀번호는 **똑같이** `401 INVALID_CREDENTIALS`. 비활성 계정이어도 비밀번호가 틀리면 같다.
- 사번·비밀번호가 모두 맞고 계정이 비활성이면 `401 ACCOUNT_DEACTIVATED`
  (`{"code": "ACCOUNT_DEACTIVATED", "message": "비활성화 된 계정입니다."}`).
  비밀번호 확인을 통과한 요청에만 계정 상태를 알려 준다. 세션을 만들거나 바꾸지 않고(세션 ID·CSRF 토큰 그대로) `last_login_at`도 갱신하지 않는다.
  화면은 로그인 화면에 "비활성화 된 계정입니다."를 보여 준다(세션 만료 처리로 보내지 않음).
- 사번 형식이 틀리면 `400 VALIDATION_ERROR`.
- ADMIN에게 이미 활성 세션이 있으면 `409 ADMIN_ALREADY_LOGGED_IN`(아래 "관리자 중복 로그인").

#### 관리자 중복 로그인

ADMIN 계정 하나에 활성 HTTP 세션은 **최대 1개**다. USER는 제한하지 않는다(여러 브라우저에서 동시에 로그인 가능).

- 브라우저 A에 활성 세션이 있으면 다른 브라우저 B의 로그인은 `409 ADMIN_ALREADY_LOGGED_IN`이다. A의 세션은 그대로 쓸 수 있다.
  ```json
  { "code": "ADMIN_ALREADY_LOGGED_IN", "message": "이미 다른 브라우저에서 로그인 중입니다. 기존 브라우저에서 로그아웃한 뒤 다시 시도해 주세요." }
  ```
- 거절된 요청은 세션을 만들거나 바꾸지 않고(세션 ID·CSRF 토큰 그대로), `last_login_at`도 갱신하지 않는다.
- 자격 증명을 먼저 확인한다. 틀린 비밀번호·없는 사번은 A의 로그인 여부와 상관없이 `401 INVALID_CREDENTIALS`(비활성 USER는 `401 ACCOUNT_DEACTIVATED`).
- 같은 세션(같은 브라우저)에서 다시 로그인하는 것은 중복으로 세지 않는다(200, 세션 ID와 CSRF 토큰은 다시 바뀐다).
- A가 로그아웃하거나 서버에서 세션이 만료되면(유휴 만료) B가 로그인할 수 있다.
  브라우저만 닫으면 서버 세션은 유휴 만료까지 남으므로, 그동안은 다른 브라우저에서 로그인할 수 없다.
- 두 브라우저가 동시에 로그인해도 정확히 한쪽만 성공한다: 사용자 id별 락 안에서 활성 세션 확인과 새 세션 등록을 한 번에 한다.
- 서버 메모리의 세션 목록(`SessionRegistry`)과 락을 쓴다. **백엔드를 여러 대로 늘리면 공유 저장소에서 확인·등록을 원자적으로 해야 한다**
  (지금 구조로는 서버마다 따로 세어 서버 수만큼 로그인될 수 있다).

### GET /api/admin/users

일반 사용자(USER) 계정 목록. **계정당 한 줄의 현재 상태**다(상태 변경 이력은 없음, 별도 기능).

| 쿼리 | 기본 | 범위 |
| --- | --- | --- |
| `page` | 0 | 0 이상 정수(0부터 시작) |
| `size` | 20 | 1~100 정수 |

```json
{
  "items": [
    { "employeeNo": "00012345", "name": "김영", "active": false,
      "createdAt": "2026-11-15T06:30:00.123456Z", "lastLoginAt": null },
    { "employeeNo": "12345678", "name": "홍길동", "active": true,
      "createdAt": "2026-11-14T01:00:00Z", "lastLoginAt": "2026-11-16T00:10:00Z" }
  ],
  "page": 0, "size": 20, "totalElements": 2, "totalPages": 1
}
```

- `role = USER`인 계정만, 활성·비활성 모두, **사번 오름차순**. ADMIN은 넣지 않는다.
- `employeeNo`는 문자열(앞자리 0 보존). 내부 id·역할·비밀번호 해시·`createdBy`는 넣지 않는다.
- 시각은 오프셋을 포함한 ISO-8601 문자열(서버·DB는 `timestamptz`). 화면에서 KST로 바꾼다. 로그인 이력이 없으면 `lastLoginAt: null`.
- `totalPages = ceil(totalElements / size)`, 0건이면 `items: []`, `totalPages: 0`. 범위를 넘는 `page`는 오류가 아니라 빈 `items`(건수는 그대로).
- 목록과 건수는 같은 읽기 전용 트랜잭션에서 두 번 조회한다(사이에 발급이 커밋되면 한 건 차이가 날 수 있다).
- 오류: 로그인 안 함 `401 UNAUTHORIZED`, USER `403 FORBIDDEN`,
  `page`·`size`가 범위 밖이거나 정수가 아니면 `400 VALIDATION_ERROR`(`message`에 어떤 값이 틀렸는지, 입력값 자체는 넣지 않음).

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
- **비활성화(`false`)하면 그 사용자의 기존 세션을 모두 회수한다.** 다른 브라우저, 같은 브라우저의 여러 탭 모두 해당.
  - DB 변경이 커밋된 뒤, 200 응답이 나가기 전에 회수한다. 실패(403·404)하거나 롤백되면 회수하지 않는다.
  - 회수된 세션으로 오는 요청은 모두 `401 UNAUTHORIZED`(세션도 그때 없어진다). 다른 사용자·관리자 세션은 그대로.
  - 열려 있는 `/api/auth/events` 연결에는 `session-revoked`를 보내고 닫는다.
  - 이미 비활성인 계정을 다시 비활성화해도 200이고, 남은 세션이 있으면 회수한다.
  - 다시 활성화(`true`)해도 회수된 세션(기존 쿠키)은 돌아오지 않는다. 새로 로그인해야 한다. 활성화는 세션을 건드리지 않는다.
- 로그인과 비활성화가 겹쳐도 비활성 계정에 쓸 수 있는 세션은 남지 않는다: 로그인은 세션을 등록한 뒤 DB에서 활성 상태를
  다시 읽고, 그사이 비활성화가 커밋됐으면 그 세션을 버리고 `401 ACCOUNT_DEACTIVATED`를 준다(비밀번호는 이미 맞았으므로).

### GET /api/auth/events (SSE)

로그인한 화면이 세션 상태를 실시간으로 받는 연결. 같은 origin에서 `EventSource('/api/auth/events')`로 연다(세션 쿠키 자동 전송).
연결할 때 보안 필터가 세션을 확인한다: 로그인 안 됨·회수·만료면 `401 UNAUTHORIZED`.

| event | 의미 | 화면 처리(mockup) |
| --- | --- | --- |
| `ready` | 연결됨 | 재연결 간격 초기화 |
| `session-revoked` | 관리자가 계정을 비활성화해 세션이 회수됨. 서버가 연결을 닫는다 | 사용자 정보를 비우고 로그인 화면으로 |
| `session-ended` | 세션이 끝남(로그아웃, 유휴 만료). 서버가 연결을 닫는다 | `/api/auth/me`로 확인 → 401이면 로그인 화면으로 |
| `: hb` (주석) | 25초마다 연결 유지용 | 없음 |

- 연결에 시간 제한이 없다. 세션이 끝나면 서버가 닫는다.
- **유휴 만료를 막지 않는다:** heartbeat는 열린 응답에 쓰는 주석 줄이라 새 요청이 아니고, 서버 세션의 마지막 접근 시각이 바뀌지 않는다.
  화면도 주기적으로 요청하지 않는다. 연결이 끊겼을 때만 `/api/auth/me`로 확인하고 다시 연결한다(1초부터 최대 30초까지 간격을 늘림).
- 서버 메모리의 세션 목록을 쓴다. 백엔드를 여러 대로 늘리면 공유 저장소가 필요하다(현재 세션 자체도 서버 메모리).
- HTTP/1.1에서는 브라우저가 같은 origin에 여는 연결 수가 제한된다(보통 6개). 탭마다 연결이 하나씩 열린다.

## 오류 코드

| code | HTTP | 언제 |
| --- | --- | --- |
| VALIDATION_ERROR | 400 | 요청 값 형식 오류, 읽을 수 없는 JSON |
| INVALID_CREDENTIALS | 401 | 로그인 실패: 없는 사번·틀린 비밀번호(구분하지 않음, 비활성 계정이어도 비밀번호가 틀리면 이것) |
| ACCOUNT_DEACTIVATED | 401 | 사번·비밀번호는 맞지만 비활성 계정(로그인 도중 비활성화된 경우 포함) |
| UNAUTHORIZED | 401 | 로그인하지 않음, 세션 만료, 관리자가 회수한 세션 |
| FORBIDDEN | 403 | 권한 없음, CSRF 토큰 없음·불일치 |
| ADMIN_OPERATION_NOT_ALLOWED | 403 | ADMIN 계정 대상 작업 |
| USER_NOT_FOUND | 404 | 대상 사번 없음 |
| USER_ALREADY_EXISTS | 409 | 사번 중복 |
| ADMIN_ALREADY_LOGGED_IN | 409 | ADMIN이 다른 브라우저에서 이미 로그인 중(자격 증명이 맞을 때만) |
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
