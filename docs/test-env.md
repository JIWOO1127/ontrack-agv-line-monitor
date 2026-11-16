# 로그인·사용자 발급 테스트 환경 (compose.test.yml)

> 상태: **변경안 — 사람 리뷰 대상** (AGENTS.md §10: compose, DB 스키마·초기화). 이슈: T3-6

개발 환경(`compose.yml`: db·backend·frontend, `db-data` 볼륨)과 **완전히 분리된 일회용 환경**이다.

| | 개발 환경 `compose.yml` | 테스트 환경 `compose.test.yml` |
| --- | --- | --- |
| Compose 프로젝트 | `sfaas3-team3` (폴더 이름) | `team3-test` |
| DB | `db`, PostgreSQL 17, 볼륨 `db-data`, 포트 5433 | `test-db`, PostgreSQL 17, **tmpfs(메모리)**, 포트 127.0.0.1:15433 |
| DB 이름·계정 | `team3` / `team3` | `team3_test` / `team3_test` |
| users 스키마 | 자동 적용 안 함(사람이 반영) | 빈 DB로 시작할 때 `docs/design/users-schema.sql` 자동 실행 |
| 백엔드 | `backend`, 8080 | `test-backend`, 127.0.0.1:18080 |
| 최초 ADMIN | (compose.yml이 아직 전달 안 함) | `.env`의 `TEST_ADMIN_*` → `BOOTSTRAP_ADMIN_*` |

## 사용법 (저장소 루트)

```bash
# 1) PostgreSQL 통합 테스트 — 명령 하나
docker compose -f compose.test.yml run --rm it

# 2) 실제 로그인·OPERATOR 발급 확인
#    .env에 TEST_ADMIN_EMPLOYEE_NO / TEST_ADMIN_NAME / TEST_ADMIN_PASSWORD 를 쓴다(세 값 모두, 기본 비밀번호 없음)
docker compose -f compose.test.yml up -d --build test-backend    # http://localhost:18080

# 3) 정리: 테스트 DB 데이터·네트워크·Gradle 캐시 볼륨까지 삭제 (이미지까지 지우려면 --rmi local 추가)
docker compose -f compose.test.yml --profile it down -v
```

- `it`는 `eclipse-temurin:21-jdk`에서 `./gradlew test --rerun --tests '*UserPostgresIntegrationTest'`를 돈다.
  로컬 JDK가 필요 없다. 첫 실행은 Gradle 의존성 다운로드로 1~2분 걸린다(캐시 볼륨 `team3-test_it-gradle-cache`).
  테스트 결과: `backend/build/test-results/test/TEST-com.sfaas3.team3.user.UserPostgresIntegrationTest.xml`
- 통합 테스트는 실행마다 새 schema(`it_...`)를 만들고 지우므로 `test-db`의 `public.users`(2번에서 쓰는 데이터)와 섞이지 않는다.
- 세 `TEST_ADMIN_*`가 모두 비어 있으면 ADMIN 없이 뜨고 경고만 남긴다. 일부만 있으면 `test-backend`가 시작하지 않는다(로그 확인).

### 2번 확인 예 (curl, bash)

```bash
B=http://localhost:18080; J=$(mktemp)
curl -s -c $J $B/api/auth/csrf > /dev/null
T() { awk '$6=="XSRF-TOKEN"{v=$7} END{print v}' $J; }
curl -s -b $J -c $J -H "X-XSRF-TOKEN: $(T)" -H 'Content-Type: application/json' \
  -d '{"employee_no":"<TEST_ADMIN_EMPLOYEE_NO>","password":"<TEST_ADMIN_PASSWORD>"}' $B/api/auth/login
curl -s -b $J -c $J -H "X-XSRF-TOKEN: $(T)" -H 'Content-Type: application/json' \
  -d '{"employee_no":"00012345","name":"Hong","password":"user1234"}' $B/api/users     # 201
```

화면으로 보려면 목업 프론트를 이 백엔드에 붙인다: `cd mockup && API_PROXY_TARGET=http://localhost:18080 npm run dev`

## 데이터가 남지 않는 이유

- `test-db` 데이터 디렉터리는 tmpfs다. 컨테이너를 지우면(재시작이 아니라 삭제) 데이터가 사라진다. 다시 띄우면 빈 DB + users 스키마로 시작한다.
- 이름 있는 볼륨은 Gradle 캐시 하나뿐이고(DB 데이터 아님) `--profile it down -v`로 지워진다.
- 개발 환경의 `db-data` 볼륨·컨테이너·포트(5433, 8080)를 쓰지 않는다. `compose.yml`은 바꾸지 않았다.

## 확인한 결과 (2026-11-14, Docker Compose v5.5.1)

- `run --rm it`: `UserPostgresIntegrationTest` 9개 통과(BUILD SUCCESSFUL, 약 1분 25초).
- `test-db` 시작 시 `public.users`와 `uq_users_single_admin` 자동 생성 확인.
- `test-backend` + `TEST_ADMIN_*`: 최초 ADMIN 생성(로그에 사번 끝 2자리만), curl 21단계 흐름(로그인·CSRF·세션 ID 변경·OPERATOR 발급·중복 409·
  비활성 로그인 차단·로그아웃) 기대대로. DB에는 BCrypt 해시만 저장, 로그에 비밀번호·사번 전체 없음.
- `down -v` 후 다시 시작: users 0행.
- 전후 비교: 개발 DB 컨테이너는 재시작되지 않았고, 볼륨 목록은 실행 전과 같다. 개발 DB에는 여전히 users 테이블이 없다(DDL 미적용).

## 알려진 점

- `it`는 `./backend`를 마운트하므로 `backend/build/`를 로컬 빌드와 함께 쓴다(내용은 같은 Gradle 결과).
- Gradle은 환경 변수를 입력으로 보지 않아 `--rerun`을 붙였다(없으면 이전 결과를 재사용할 수 있음).
- `test-backend` 이미지는 `backend/Dockerfile`로 빌드한다(테스트는 건너뛰고 jar만). 코드를 바꾸면 `--build`로 다시 띄운다.
