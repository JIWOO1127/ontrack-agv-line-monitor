# T3-6 사용자 관리·관리자 권한 화면 프론트 구현 요청서

작성일은 2026-11-16이다. `feat/T3-6-backend`의 `5e4baffc6010acfc9b00d6adefa5bf5d3f12e27f`에 구현된 사용자 관리 화면과 인증 처리를 `frontend/`로 옮길 때 참고한다.

원본 화면은 해당 브랜치의 `mockup/src/views/AdminUsersView.vue`에 있다. 현재 작업 트리의 `frontend/`에는 로그인·권한 스토어·HTTP 공통 처리가 있으며, 사용자 관리 화면과 세션 통지 처리를 추가로 연결해야 한다.

## 현재 구현 상태와 요청 범위

2026-11-16에 `feat/T3-24-master-data-admin`, HEAD `206a82d`의 사용자 관리 컨트롤러·DTO·보안 설정과 현재 프론트를 다시 대조했다.

| 기능 | 백엔드 상태 | 프론트 요청 |
| --- | --- | --- |
| 사용자 목록·발급·활성 상태 변경 | `/api/users` 구현 | 아래 계약에 맞춰 C03 화면·API 모듈 연결 |
| 관리자 권한 | 사용자 관리·Excel 내보내기 ADMIN 검사 구현 | 메뉴 표시와 직접 URL 진입 모두 ADMIN 검사 |
| 세션 회수·관리자 중복 로그인 | 구현 | 세션 통지와 로그인 오류 안내 연결 |
| 기준정보 조회·Excel 다운로드 | 구현 | [기준정보 요청서](master-data-frontend.md) 적용 |
| 기준정보 Excel 업로드·행 편집 | 준비 중 | 서버 반영 전까지 준비 중 상태 표시. 상세 계약은 [관리 API 초안](master-data-admin.md) 참고 |
| 감사 로그 조회·저장 | 준비 중 | `/api/audit-logs` 연동은 백엔드 구현 후 진행 |

화면 설계서의 관리 진입점은 `/admin`이다. 기준정보·사용자 탭을 이 진입점에서 열고, 원본의 `/admin/users`를 유지할 경우 같은 사용자 탭으로 연결하도록 요청한다. 원본 화면 구성과 현재 API 계약의 대응은 아래에 정리했다. [화면 설계서 §6](https://sfaas3-team3.atlassian.net/wiki/spaces/T3/pages/4915235/OnTrack)

감사 로그에는 계획 발행·기준정보 반영·사용자 변경을 기록해야 한다. 현재 계획 발행은 서버 로그만 남기고 사용자 표에는 현재 변경자·변경 시각을 저장한다. 감사 이력 조회용 저장소·조회 API·ADMIN 전용 인가 규칙은 추가 구현이 필요하다. 계정 목록의 등록일·마지막 로그인은 아래 사용자 관리 화면에서 표시한다.

## 1. 구현된 화면과 동작

| 영역 | 원본 구현 동작 |
| --- | --- |
| 진입 | `/admin/users`, 라우트 이름 `admin-users`, ADMIN 전용 |
| 메뉴 | 헤더의 사용자 관리 메뉴를 ADMIN에게 표시 |
| 계정 발급 | 사번·이름·초기 비밀번호·비밀번호 확인을 입력해 일반 사용자 계정 생성 |
| 활성 상태 변경 | 사번 직접 입력 또는 목록의 행 버튼으로 활성화·비활성화 |
| 비활성화 확인 | 해당 사용자의 모든 로그인 세션이 종료된다는 확인창 표시 |
| 계정 목록 | 사번·이름·활성 상태·등록일·마지막 로그인·상태 변경 버튼 표시 |
| 목록 갱신 | 첫 진입, 새로고침, 페이지 이동, 계정 발급·상태 변경 성공 후 서버 재조회 |
| 페이지 이동 | 페이지당 20건, 이전·다음 버튼과 현재 페이지 표시 |
| 조회 상태 | 초기 로딩, 빈 목록, 조회 실패와 다시 시도, 정상 목록 표시 |
| 시각 | 브라우저 시간대와 관계없이 KST `YYYY-MM-DD HH:mm` 표시. 빈 값·해석 불가 값은 `—` |

목록은 계정별 현재 활성 상태와 등록·마지막 로그인 시각을 보여 준다. 변경자·변경 시각·변경 전후 값에 대한 감사 이력은 별도 구현 범위다. 원본 커밋 제목의 “계정 이력”은 이 목록 구현을 가리킨다.

## 2. 참고할 원본 파일

아래 경로는 모두 `feat/T3-6-backend`의 위 커밋을 기준으로 한다. 다른 브랜치에서 확인할 때는 `git show feat/T3-6-backend:<경로>`로 읽을 수 있다.

| 경로 | 역할 |
| --- | --- |
| `mockup/src/views/AdminUsersView.vue` | 발급 폼, 상태 변경 폼, 계정 목록과 페이지 UI |
| `mockup/src/admin/userList.js` | 조회 상태, 페이지 이동, 늦게 도착한 응답 무시, KST 표시 |
| `mockup/src/api/adminUsers.js` | 계정 목록·발급·활성 상태 변경 API |
| `mockup/src/auth/rules.js` | 입력 검증, 서버 오류 코드별 안내 문구 |
| `mockup/src/auth/guard.js` | 로그인·역할별 접근 검사, 로그인 후 복귀 경로 검사 |
| `mockup/src/router.js` | ADMIN 라우트 등록과 가드 연결 |
| `mockup/src/components/overlay/AppHeader.vue` | ADMIN 전용 메뉴 표시 |
| `mockup/src/api/http.js` | 세션 쿠키, CSRF, 오류 변환, 공통 401 처리 |
| `mockup/src/api/authEvents.js` | `/api/auth/events` EventSource 연결 |
| `mockup/src/auth/sessionWatch.js` | 세션 통지 수신·연결 종료·재연결 관리 |
| `mockup/src/stores/auth.js` | 로그인 상태 복원, 만료·회수 안내 |
| `mockup/src/main.js` | 로그인 상태에 따른 감시 시작·종료, 로그인 화면 이동 |
| `mockup/src/views/LoginView.vue` | 중복 로그인·비활성 계정·세션 회수 안내 표시 |

## 3. API 계약 차이와 이식 기준

원본 브랜치의 API와 현재 통합 코드의 API에는 아래 차이가 있다. `frontend/`에 연결할 때는 현재 `docs/api/auth.md`와 `backend/src/main/java/com/sfaas3/team3/user/controller/UserController.java`의 계약을 적용한다. 아래 “현재” 열은 문서 작성 시 작업 트리 HEAD `206a82d3861172af37c6497afde9f03890667ef6`을 확인한 결과다.

| 항목 | 원본 `feat/T3-6-backend` | 현재 통합 계약 |
| --- | --- | --- |
| 일반 사용자 역할 | `USER` | `OPERATOR` |
| 목록·발급 URL | `/api/admin/users` | `/api/users` |
| 활성 상태 변경 URL | `/api/admin/users/{employeeNo}/active` | `/api/users/{employee_no}` |
| 사번 JSON 필드 | `employeeNo` | `employee_no` |
| 목록 시각 필드 | `createdAt`, `lastLoginAt` | `created_at`, `last_login_at` |
| 목록 응답 | `{items, page, size, totalElements, totalPages}` | `{items, total}` |
| 시각 응답 | 오프셋이 포함된 ISO-8601 | ISO-8601 `+09:00` |
| 미인증 오류 코드 | `UNAUTHORIZED` | `UNAUTHENTICATED` |
| 오류 본문 | `{code, message}` | `{status, code, message, errors, ts}` |

화면 URL `/admin/users`는 Vue 라우트다. 서버 요청 URL은 위 표의 현재 통합 계약을 사용한다. Vue 내부 상태에는 기존 `employeeNo`를 사용하고 API 경계에서 `employee_no`를 변환할 수 있다.

### 현재 계약의 요청·응답

모든 사용자 관리 API는 ADMIN 권한이 필요하다. 세션 쿠키 `JSESSIONID`로 인증하며 POST·PATCH에는 `X-XSRF-TOKEN`을 붙인다.

| 기능 | 요청 | 성공 |
| --- | --- | --- |
| 목록 | `GET /api/users?page=0&size=20` | `200`, 아래 목록 JSON |
| 발급 | `POST /api/users`, `{employee_no, name, password}` | `201`, `{employee_no, name, role:"OPERATOR", active:true}` |
| 상태 변경 | `PATCH /api/users/{employee_no}`, `{active:false}` 또는 `{active:true}` | `200`, `{employee_no, name, role:"OPERATOR", active}` |

목록 응답의 형식 예시다. 사번과 이름은 설명용 값이다.

```json
{
  "items": [
    {
      "employee_no": "00012345",
      "name": "예시 사용자",
      "active": true,
      "created_at": "2026-11-16T09:00:00+09:00",
      "last_login_at": null
    }
  ],
  "total": 1
}
```

- `page`는 0부터 시작한다. `size` 기본값은 20, 허용 범위는 1~100이다.
- OPERATOR 계정의 활성·비활성 상태를 모두 조회하며 사번 오름차순이다.
- 화면에서 요청한 `page`, `size`를 보관하고 `Math.ceil(total / size)`로 페이지 수를 계산한다.
- 범위를 넘긴 페이지는 빈 `items`로 응답한다. 원본 `userList.js`의 범위 보정 로직을 이 응답 구조에 맞춘다.
- `last_login_at`이 `null`이면 `—`를 표시한다.
- 원본은 재조회 중 기존 목록을 유지하고, 요청 순번으로 늦게 도착한 이전 응답을 무시한다. 같은 동작을 유지한다.

## 4. 폼 검증과 처리 결과

| 입력 | 원본 검증 규칙 |
| --- | --- |
| 사번 | 필수, 정확히 8자리 숫자 문자열. `00012345`의 앞자리 0 보존 |
| 이름 | 앞뒤 공백 제거 후 필수, 최대 50자 |
| 초기 비밀번호 | 영문과 숫자를 각각 하나 이상 포함, UTF-8 기준 72바이트 이하 |
| 비밀번호 확인 | 초기 비밀번호와 일치. 화면 검증에 사용 |

비밀번호 최소 길이는 팀 결정이 필요하다. 원본은 영문·숫자 포함과 최대 바이트 수를 검사한다. 서버 응답의 검증 오류도 표시해야 한다.

- 발급 중에는 제출 버튼을 비활성화한다. 발급 성공 후 폼 전체를 초기화하고 목록을 다시 조회한다.
- 서버에 발급을 요청한 뒤에는 성공·실패 모두 비밀번호와 확인 값을 비운다. 서버 호출 전 입력 검증에서 종료된 경우에는 값을 유지한다.
- `USER_ALREADY_EXISTS`는 사번 입력란 아래에 표시한다. 나머지 발급 오류는 폼의 결과 영역에 표시한다.
- 상태 변경 요청 중에는 상태 변경 버튼들의 중복 클릭을 막는다.
- 비활성화 확인을 취소하면 요청을 보내지 않는다. 성공 시 결과 안내와 목록 재조회를 수행한다.
- 원본은 발급·상태 변경 성공 뒤 현재 페이지를 다시 조회한다. 새 계정의 위치는 서버의 사번 정렬을 따른다.

## 5. 접근 제어와 세션 처리

### 메뉴와 라우트

현재 `frontend/src/stores/session.js`의 `isAdmin`, `can('admin')`을 활용해 사용자 관리 메뉴와 라우트 접근을 제어한다. 현재 라우터에는 로그인 검사까지 구현되어 있으므로 ADMIN 역할 검사도 연결한다. 감사 로그 화면이 추가될 때는 `can('auditLog')`에 연결한다.

원본 가드는 첫 진입·새로고침 때 `/api/auth/me`로 세션을 복원한다. 비로그인 접근은 로그인 화면으로 보내고 원래 경로를 `redirect`로 전달한다. 로그인 후 해당 경로로 복귀하며 ADMIN 권한이 부족하면 관제로 이동한다.

### 관리자 중복 로그인

- ADMIN의 활성 세션은 최대 1개다. 다른 브라우저에서 이미 로그인했다면 `409 ADMIN_ALREADY_LOGGED_IN`을 안내한다.
- 안내 문구는 “이미 다른 브라우저에서 로그인 중입니다. 기존 브라우저에서 로그아웃한 뒤 다시 시도해 주세요.”다.
- 먼저 로그인한 브라우저의 세션은 계속 사용할 수 있다. 같은 세션에서 다시 로그인하면 성공한다.
- 기존 브라우저가 로그아웃하거나 서버 세션이 만료되면 다른 브라우저에서 로그인할 수 있다. 브라우저 종료 후에도 서버 세션은 만료까지 남을 수 있다.
- OPERATOR는 여러 브라우저에서 로그인할 수 있다.

### 비활성화와 실시간 세션 통지

비활성화가 성공하면 서버는 해당 사용자의 기존 세션을 모두 회수한다. 다시 활성화한 사용자는 새로 로그인해야 한다.

원본의 `authEvents.js`, `sessionWatch.js`, 인증 스토어와 `main.js` 연결을 함께 참고한다.

| 수신 상황 | 원본 화면 동작 |
| --- | --- |
| 로그인 상태 진입 | `EventSource('/api/auth/events')` 연결 |
| `ready` | 재연결 대기 시간을 초기화 |
| `session-revoked` | 연결 종료, 사용자 정보 삭제, 로그인 화면 이동, “관리자가 계정을 비활성화하여 로그아웃되었습니다.” 안내 |
| `session-ended` 또는 연결 오류 | `/api/auth/me`로 세션 재확인 |
| 재확인 결과 401 | 사용자 정보 삭제 후 로그인 화면 이동 |
| 재확인 성공 또는 일시적 통신 실패 | 재연결 간격을 1초부터 2배씩 늘려 최대 30초까지 재시도 |
| 로그아웃 | EventSource와 재연결 타이머 종료 |

세션을 주기적으로 조회하면 유휴 만료 시간이 늘어나므로, 원본은 연결 종료 시 재확인한다. 서버 heartbeat는 SSE 주석이며 화면 처리 없이 연결 유지에 사용한다.

현재 `frontend/src/api/auth.js`의 `me()`는 401을 `null`로 변환한다. 원본 `auth.recheck()`를 옮길 때 이 반환 규칙에 맞춰 세션 종료를 판단해야 한다. 또한 현재 `loadMe()`는 결과를 캐시하므로 세션 재확인 시 강제 갱신이나 API 직접 호출이 필요하다. 가짜 데이터 모드에서는 세션 SSE를 여는 조건을 별도로 처리해야 한다.

## 6. 오류 표시

| HTTP·코드 | 화면 처리 |
| --- | --- |
| `400 VALIDATION_ERROR` | `errors[].field`, `errors[].reason`을 입력 필드와 연결. `employee_no`는 화면의 사번 필드로 변환 |
| `401 UNAUTHENTICATED` | 일반 API에서 사용자 정보 삭제 후 로그인 화면 이동 |
| `401 INVALID_CREDENTIALS` | 로그인 폼에 사번·비밀번호 오류 표시 |
| `401 ACCOUNT_DEACTIVATED` | 로그인 폼에 “비활성화 된 계정입니다.” 표시 |
| `403 FORBIDDEN` | 권한 또는 CSRF 오류 안내 |
| `403 ADMIN_OPERATION_NOT_ALLOWED` | 관리자 계정의 활성 상태 변경 제한 안내 |
| `404 USER_NOT_FOUND` | 대상 사번을 확인하도록 안내 |
| `409 USER_ALREADY_EXISTS` | 발급 폼의 사번 필드에 중복 안내 |
| `409 ADMIN_ALREADY_LOGGED_IN` | 로그인 폼에 기존 브라우저 로그아웃 안내 |
| 네트워크·5xx | 실패 안내와 재시도 제공 |

현재 `frontend/src/api/http.js`의 `request()`, `ApiError`, `setUnauthorizedHandler()`를 활용한다. 로그인 실패 401은 로그인 폼에서 표시하도록 기존 `skipAuthRedirect` 처리를 유지한다. 로그인 후 갱신된 `XSRF-TOKEN` 쿠키 값을 다음 변경 요청에 사용한다.

현재 HTTP 모듈에도 변경 요청의 `403 FORBIDDEN`에 대해 CSRF를 갱신하고 한 번 재시도하는 처리가 있다. 사용자 관리 API는 이 공통 `request()`를 사용한다.

## 7. 프론트 반영 시 확인할 항목

- [ ] 사용자 관리 화면과 ADMIN 전용 메뉴·라우트가 연결된다.
- [ ] `frontend/src/api/`에서 현재 계약의 URL과 snake_case 필드를 사용한다.
- [ ] 목록의 `total`을 이용해 페이지 수를 계산하고 로딩·빈 목록·실패를 구분한다.
- [ ] 사번의 앞자리 0, 이름 공백·길이, 비밀번호 바이트 수와 확인 값을 검증한다.
- [ ] 계정 발급·상태 변경 성공 후 목록을 재조회한다.
- [ ] 중복 사번과 중복 관리자 로그인 오류를 해당 폼에 표시한다.
- [ ] 비활성화 확인 취소, 중복 클릭 방지, 비밀번호 초기화가 동작한다.
- [ ] 여러 브라우저·여러 탭에서 비활성화된 사용자의 열린 화면이 로그인 화면으로 이동한다.
- [ ] 재활성화 후 새 로그인이 가능하고 이전 세션은 회수 상태를 유지한다.
- [ ] SSE 종료·재연결·로그아웃 시 연결과 타이머를 정리한다.
- [ ] `last_login_at: null`과 UTC 날짜를 넘어가는 KST 시각을 올바르게 표시한다.

## 8. 참고 테스트와 검증 범위

원본 브랜치에는 아래 Node 테스트가 있다.

| 테스트 파일 | 확인 범위 |
| --- | --- |
| `mockup/src/admin/userList.test.js` | 조회 상태, 페이지 이동, 재조회, 오래된 응답 무시, KST 표시 |
| `mockup/src/api/adminUsers.test.js` | 목록 요청 경로·파라미터·오류 전달 |
| `mockup/src/auth/rules.test.js` | 입력 검증과 오류 문구 |
| `mockup/src/auth/guard.test.js` | 로그인·ADMIN 접근 검사와 복귀 경로 |
| `mockup/src/api/http.test.js` | CSRF·공통 401·통신 오류 처리 |
| `mockup/src/api/authEvents.test.js` | SSE 이벤트 전달·연결 종료 |
| `mockup/src/auth/sessionWatch.test.js` | 회수 통지·세션 재확인·재연결 |
| `mockup/src/stores/auth.test.js` | 세션 복원·로그인·로그아웃·세션 회수 |

원본 브랜치가 체크아웃된 환경에서 `mockup/`을 작업 디렉터리로 두고 아래 명령으로 관련 테스트를 실행할 수 있다.

```powershell
node --test src/admin/userList.test.js src/api/adminUsers.test.js src/auth/rules.test.js src/auth/guard.test.js src/api/http.test.js src/api/authEvents.test.js src/auth/sessionWatch.test.js src/stores/auth.test.js
```

작성 시 위 커밋에서 관련 소스·테스트를 임시 디렉터리로 추출하고 위 명령을 실행했다. Node.js `v26.7.0`과 로컬에 설치된 Vue·Pinia를 사용했으며 **52개 통과, 실패 0개**였다. 원본 잠금 파일 기준의 새 의존성 설치와 브라우저에서의 화면 확인은 실행하지 못함.

화면 이식 후에는 현재 `frontend/`의 테스트 구성에 맞춰 API 변환·페이지 계산·세션 처리와 Vue 화면 동작을 검증한다.
