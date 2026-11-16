# OnTrack Backend

OnTrack 백엔드는 Spring Boot 기반 API 서버다. 현재 구현 범위는 상태 확인, Spring Security 세션 인증, 최초 관리자 등록, 일반 사용자 계정 발급 및 활성화 관리다. JWT와 공개 회원가입은 사용하지 않는다.

## 현재 구현

| 도메인 | 기능 |
| --- | --- |
| `health` | 애플리케이션·PostgreSQL 상태 확인 |
| `auth` | CSRF 발급, 로그인, 현재 사용자 조회, 로그아웃 |
| `user` | 최초 ADMIN bootstrap, OPERATOR 계정 발급, 활성화·비활성화 |
| `common` | 공통 오류 코드와 JSON 예외 응답 |

AGV·생산·설비·알림 데이터 API는 아직 구현 범위가 아니다.

## 실행 환경

- Java 21 이상
- PostgreSQL 17
- Spring Boot 4.1.2

```bash
# Linux/macOS
./gradlew test
./gradlew bootRun

# Windows
gradlew.bat test
gradlew.bat bootRun
```

로컬 Java 설치 없이 실제 PostgreSQL 인증 흐름을 확인하려면 저장소 루트에서 다음 테스트 환경을 사용한다.

```bash
docker compose -f compose.test.yml run --rm it
```

데이터베이스 접속값은 환경변수로 설정한다.

| 환경변수 | 로컬 기본값 | 설명 |
| --- | --- | --- |
| `DB_URL` | `jdbc:postgresql://localhost:5433/team3` | PostgreSQL JDBC URL |
| `DB_USER` | `team3` | DB 사용자 |
| `DB_PASSWORD` | `team3-local-only` | DB 비밀번호 |
| `MASTER_DATA_DIR` | `../docs/design/master-data` | 기준정보 JSON 폴더(작업 폴더 기준). 시작할 때 16개를 검사하고 틀리면 시작하지 않는다 |
| `MASTER_DATA_ENABLED` | `true` | 기준정보 시작 검사 사용 여부 |
| `MASTER_DATA_LOAD_TO_DB` | `false` | 검사 통과 후 `master_data_row`에 적재. 테이블 반영 전에는 false |

> Docker 이미지에는 `docs/`가 없어서 `MASTER_DATA_DIR`과 폴더 마운트가 필요하다. 설명·compose 변경안: [기준정보 시작 검사·적재](../docs/design/master-data-load.md)

운영 비밀번호를 코드나 저장소에 기록하지 않는다. 로컬 값은 커밋되지 않는 루트 `.env`에 보관하고, 키 목록만 `.env.example`로 관리한다.

> 현재 `users` 테이블은 아직 자동 생성되지 않는다. [사용자 스키마 제안](../docs/design/users-schema.md)을 사람이 검토하고 반영하기 전에는 실제 DB를 사용하는 인증 기능이 시작되지 않는다.

## 패키지 구조

백엔드는 **Domain-based + 내부 Layered Architecture**를 사용한다.

```text
src/main/java/com/sfaas3/team3/
├─ auth/
│  ├─ config/       Spring Security, 세션, CSRF 설정
│  ├─ controller/   로그인, 로그아웃, 현재 사용자, CSRF API
│  ├─ domain/       세션에 저장되는 인증 사용자
│  ├─ dto/          인증 요청·응답
│  └─ service/      사번·비밀번호 검증
├─ user/
│  ├─ config/       최초 ADMIN bootstrap
│  ├─ controller/   관리자용 사용자 관리 API
│  ├─ domain/       사용자, 역할, 사번·비밀번호 규칙
│  ├─ dto/          사용자 관리 요청·응답
│  ├─ repository/   사용자 저장소 인터페이스와 JDBC 구현
│  └─ service/      계정 발급과 활성화 관리
└─ common/
   └─ exception/    공통 오류 코드와 전역 예외 처리
```

호출 방향은 다음 순서를 지킨다.

```text
Controller → Service → Repository
```

- Controller는 Repository를 직접 호출하지 않는다.
- API에서 DB 모델을 직접 반환하지 않고 응답 DTO로 변환한다.
- 트랜잭션은 Service에서 관리한다.
- Repository는 인터페이스 뒤에 두어 테스트에서 가짜 구현으로 교체할 수 있다.

## 로그인 정책

- 로그인 ID는 정확히 8자리 ASCII 숫자로 구성된 사번이다.
- 사번은 앞자리 `0`을 보존하기 위해 문자열로 처리한다.
- 비밀번호는 영문과 숫자를 각각 하나 이상 포함해야 한다.
- BCrypt 제한에 맞춰 비밀번호는 UTF-8 기준 72바이트 이하여야 한다.
- DB에는 평문 비밀번호가 아닌 BCrypt 해시만 저장한다.
- 역할은 `ADMIN`, `OPERATOR`(관제 요원) 두 개뿐이다(interface.md §5, 11/16 결정. 예전 이름 `USER`).
- 시스템의 `ADMIN`은 한 명만 존재한다.
- `ADMIN`만 `OPERATOR`(관제 요원) 계정을 발급하고 활성화 상태를 바꿀 수 있다.
- 회원가입, 비밀번호 재설정, 추가 ADMIN 생성, 역할 변경 API는 제공하지 않는다.
- 없는 사번, 잘못된 비밀번호, 비활성 사용자는 모두 동일한 `401 INVALID_CREDENTIALS`로 응답한다.

## 최초 관리자

DB에 ADMIN이 없을 때 다음 환경변수로 최초 관리자 한 명을 등록한다.

```dotenv
BOOTSTRAP_ADMIN_EMPLOYEE_NO=00000001
BOOTSTRAP_ADMIN_NAME=관리자
BOOTSTRAP_ADMIN_PASSWORD=changeMe1234
```

동작 규칙:

- 세 환경변수가 모두 설정됐을 때만 최초 ADMIN을 생성한다.
- 기존 ADMIN이 있으면 계정을 추가하거나 비밀번호를 덮어쓰지 않는다.
- 일부 환경변수만 설정됐거나 값이 규칙에 맞지 않으면 애플리케이션 시작을 중단한다.
- ADMIN이 두 명 이상이면 자동으로 수정하지 않고 시작을 중단한다.
- 사번 전체와 평문 비밀번호는 로그에 남기지 않는다.

위 값은 예시다. 실제 비밀번호를 README, `.env.example`, 커밋 또는 로그에 기록하지 않는다.

## 인증 흐름

브라우저는 `JSESSIONID` 세션 쿠키와 `XSRF-TOKEN` CSRF 쿠키를 함께 사용한다.

1. `GET /api/auth/csrf`로 CSRF 토큰을 받는다.
2. 로그인 요청의 `X-XSRF-TOKEN` 헤더에 토큰을 넣는다.
3. `POST /api/auth/login`에 사번과 비밀번호를 보낸다.
4. 인증에 성공하면 서버가 세션 ID를 변경하고 인증 정보를 세션에 저장한다.
5. 로그인 과정에서 CSRF 토큰도 새로 발급되므로 이후 요청에는 새 토큰을 사용한다.
6. 로그아웃하면 세션과 인증 정보가 제거된다.

Vue에서 API 서버가 다른 origin에 있다면 쿠키 전송을 위해 `withCredentials: true` 설정도 필요하다. 실제 배포 origin과 CORS 정책은 별도 인프라 결정에 따른다.

## API

| 메서드 | 경로 | 권한 | 설명 |
| --- | --- | --- | --- |
| `GET` | `/api/auth/csrf` | 공개 | CSRF 토큰 발급 |
| `POST` | `/api/auth/login` | 공개 + CSRF | 사번·비밀번호 로그인 |
| `GET` | `/api/auth/me` | 로그인 사용자 | 현재 사용자 조회 |
| `GET` | `/api/auth/events` | 로그인 사용자 | 세션 상태 실시간 통지(SSE: 권한 회수·세션 종료) |
| `POST` | `/api/auth/logout` | CSRF | 세션 로그아웃 |
| `POST` | `/api/users` | ADMIN + CSRF | OPERATOR 계정 발급 |
| `PATCH` | `/api/users/{employee_no}` | ADMIN + CSRF | OPERATOR 활성화 상태 변경 |

### 로그인 요청

```http
POST /api/auth/login
Content-Type: application/json
X-XSRF-TOKEN: <csrf-token>
```

```json
{
  "employee_no": "00000001",
  "password": "example1234"
}
```

성공 응답에는 내부 사용자 ID와 비밀번호 관련 값이 포함되지 않는다.

```json
{
  "employee_no": "00000001",
  "name": "관리자",
  "role": "ADMIN"
}
```

### 일반 사용자 발급

```http
POST /api/users
Content-Type: application/json
X-XSRF-TOKEN: <csrf-token>
```

```json
{
  "employee_no": "12345678",
  "name": "홍길동",
  "password": "example1234"
}
```

요청에서 역할을 받지 않으며 생성되는 계정의 역할은 항상 `OPERATOR`다.

### 사용자 활성화 상태 변경

```http
PATCH /api/users/12345678
Content-Type: application/json
X-XSRF-TOKEN: <csrf-token>
```

```json
{
  "active": false
}
```

ADMIN 계정에는 이 API를 적용할 수 없다. 비활성화가 커밋되면 그 OPERATOR의 기존 세션(모든 브라우저·탭)을 응답 전에 모두 회수한다.
회수된 세션의 요청은 `401 UNAUTHENTICATED`이고, 열려 있는 화면은 `GET /api/auth/events`(SSE) 통지를 받아 로그인 화면으로 이동한다.
비활성 OPERATOR는 새로 로그인할 수 없고, 다시 활성화해도 회수된 세션은 돌아오지 않는다(새로 로그인해야 한다).

자세한 요청·응답과 오류 코드는 [인증 API 문서](../docs/api/auth.md)를 참고한다.

## 오류 응답

오류 응답은 공통 형식을 사용한다.

```json
{
  "code": "INVALID_CREDENTIALS",
  "message": "사번 또는 비밀번호가 올바르지 않습니다."
}
```

내부 SQL, 스택 트레이스, 평문 비밀번호와 비밀번호 해시는 응답에 포함하지 않는다.

## 테스트

```bash
./gradlew test
```

인증·사용자 테스트는 다음 동작을 포함한다.

- ADMIN/OPERATOR 로그인과 세션 유지
- 세션 고정 공격 방지를 위한 세션 ID 변경
- CSRF 토큰 발급·검증·재발급
- 동일한 로그인 실패 응답
- 로그아웃 후 보호 API 접근 차단
- ADMIN/OPERATOR 권한 구분
- OPERATOR 계정 발급, 중복 사번 방지
- OPERATOR 활성화·비활성화
- 최초 ADMIN의 멱등성 및 단일 관리자 규칙
- API 응답의 비밀번호·내부 필드 비노출

기본 `./gradlew test`는 DB 대신 메모리 `UserRepository`를 쓰는 Service/API 테스트만 돌고, 실제 PostgreSQL 통합 테스트(`UserPostgresIntegrationTest`)는 건너뛴다.

### 실제 PostgreSQL 통합 테스트

저장소 루트의 `compose.test.yml`은 기존 개발 DB와 분리된 PostgreSQL 17을 사용한다.

```text
개발 DB       db / localhost:5433 / db-data 볼륨
테스트 DB     test-db / localhost:15433 / tmpfs
개발 Backend  localhost:8080
테스트 Backend localhost:18080
```

PowerShell 예시:

```powershell
$env:TEST_DB_PASSWORD = "로컬 테스트 전용 비밀번호"
docker compose -f compose.test.yml run --rm it
```

통합 테스트는 다음을 실제 PostgreSQL과 JDBC로 확인한다.

- `users` 스키마와 DB 제약
- 환경변수 기반 최초 ADMIN 등록
- BCrypt 해시 저장
- 세션 로그인과 `last_login_at`
- ADMIN의 OPERATOR 계정 발급과 중복 방지
- OPERATOR 활성화·비활성화
- ADMIN/OPERATOR 접근 권한
- 로그아웃

테스트용 Backend를 직접 실행하려면 다음 환경변수를 현재 셸에 설정한다.

```powershell
$env:TEST_DB_PASSWORD = "로컬 테스트 전용 비밀번호"
$env:TEST_ADMIN_EMPLOYEE_NO = "00000001"
$env:TEST_ADMIN_NAME = "테스트관리자"
$env:TEST_ADMIN_PASSWORD = "영문과 숫자를 포함한 테스트 비밀번호"

docker compose -f compose.test.yml up -d --build test-backend
```

확인 주소:

```text
http://localhost:18080/api/health
http://localhost:18080/api/auth/csrf
```

종료:

```powershell
docker compose -f compose.test.yml --profile it down --remove-orphans
```

테스트 DB는 tmpfs를 사용하므로 컨테이너가 제거되면 데이터도 사라진다. 기존 `db-data` 볼륨에는 영향을 주지 않는다. 자세한 내용은 [테스트 환경 문서](../docs/test-env.md)를 참고한다.

## 사람 리뷰가 필요한 항목

다음 항목은 `AGENTS.md §10`에 따라 사람이 확인한 뒤 반영한다.

- `users` 테이블과 DB 마이그레이션 (변경안: `docs/design/users-schema.sql`)
- Spring Security·Validation 의존성이 추가된 `build.gradle`
- 테스트 환경 `compose.test.yml`
- 일반 실행 환경에서 bootstrap 환경변수를 전달하기 위한 `compose.yml` 변경
