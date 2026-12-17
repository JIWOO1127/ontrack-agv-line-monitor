# 처음 하는 사람을 위한 가이드

Docker, CI, Spring Boot, Vue를 처음 써도 따라올 수 있게 썼습니다.
**전부 읽을 필요는 없습니다.** 지금 필요한 부분만 보세요.

| 하고 싶은 것 | 볼 곳 |
| --- | --- |
| 일단 실행해 보고 싶다 | [1. 실행하기](#1-실행하기) |
| 폴더가 너무 많아서 어디를 봐야 할지 모르겠다 | [2. 폴더 지도](#2-폴더-지도) |
| Docker가 뭔지 모르겠다 | [3. Docker](#3-docker) |
| PR에 뜨는 ✅ ❌가 뭔지 모르겠다 | [4. CI](#4-ci-자동-검사) |
| 백엔드(Spring Boot) 코드를 어디에 쓰나 | [5. 백엔드](#5-백엔드-spring-boot) |
| 화면(Vue) 코드를 어디에 쓰나 | [6. 프론트엔드](#6-프론트엔드-vue) |
| 내 작업을 올리는 순서 | [7. 작업 순서](#7-내-작업을-올리는-순서) |
| 막혔다 | [8. 자주 막히는 곳](#8-자주-막히는-곳) |
| 설비 DAS·실물 PLC/인버터를 연결하고 싶다 | [설비 DAS 사용 가이드](guides/equipment-das.md) |
| 격리 로컬 데모·NG 시연·이전 기록 초기화 | [로컬 데모 안내](guides/local-demo.md) |

---

## 1. 실행하기

### 준비물 (한 번만)
- **Docker Desktop**: 설치 후 실행. 왼쪽 아래에 `Engine running`이 보이면 OK
- **JDK 21**: `java -version`으로 확인. **25는 안 된다**(Gradle 8.14.3이 JDK 25에서 돌지 않음). 25가 깔려 있으면 지우지 말고 JDK 21을 하나 더 두고 Gradle만 21로 돌린다(8장 표)
- **Node.js 24**: `node -v`로 확인
- **Git**: `git --version`으로 확인

### 가장 쉬운 방법: 전부 Docker로
```powershell
git clone https://github.com/sfaas3-team3/sfaas3-team3.git
cd sfaas3-team3
docker compose --profile app up -d --build
```
- 처음에는 몇 분 걸립니다 (재료를 내려받는 중).
- 브라우저에서 **http://localhost:5173** → `API: UP`, `DB: UP`이 보이면 성공.
- 끄기: `docker compose --profile app down`

### 평소 개발할 때
| 무엇 | 어떻게 | 주소 |
| --- | --- | --- |
| DB | `docker compose up -d` | localhost:5433 |
| 백엔드 | IntelliJ에서 `backend` 폴더 열기 → `Team3Application` ▶ 실행 | http://localhost:8080/api/health |
| 프론트 | VS Code에서 `frontend` 폴더 열기 → 터미널에서 `npm ci` → `npm run dev` | http://localhost:5173 |

**왜 나눠서 실행하나요?** 전부 Docker로 돌리면, 코드를 고칠 때마다 다시 빌드해야 해서 느립니다.
개발 중에는 DB만 Docker로 두고, 코드는 IDE에서 바로 실행합니다.

---

## 2. 폴더 지도

**평소에 고치는 곳은 두 군데뿐입니다.** 나머지는 설정이라 거의 안 건드립니다.

```
sfaas3-team3/
│
├─ backend/src/main/java/...   ★ 백엔드 코드 (자주 고침)
├─ backend/src/test/java/...   ★ 백엔드 테스트 (자주 고침)
├─ frontend/src/               ★ 화면 코드와 테스트 (자주 고침)
│
├─ docs/                       설계 문서, 결정 기록(adr), 이 가이드
├─ README.md                   저장소 소개, 실행 방법
├─ AGENTS.md                   팀 규칙 (사람 + AI 공통)
│
│  ── 아래는 설정 파일. 담당자 말고는 거의 안 건드림 ──
├─ compose.yml                 Docker로 무엇을 띄울지 (DB, 백엔드, 프론트)
├─ .github/workflows/ci.yml    자동 검사(CI) 설정
├─ .github/pull_request_template.md   PR 쓸 때 나오는 양식
├─ backend/build.gradle        백엔드 라이브러리 목록과 버전
├─ backend/Dockerfile          백엔드를 Docker 이미지로 만드는 법
├─ backend/gradlew, gradle/    Gradle(빌드 도구) 실행기. 그냥 두면 됨
├─ frontend/package.json       프론트 라이브러리 목록과 명령
├─ frontend/Dockerfile, nginx.conf   프론트를 Docker 이미지로 만드는 법
├─ frontend/vite.config.js 등  프론트 도구 설정
├─ .gitignore, .gitattributes, .editorconfig, .nvmrc, .env.example   Git·편집기·버전 설정
└─ .claude/, .idea/, .vscode/  AI·IDE 개인 설정 (대부분 커밋 안 됨)
```

---

## 3. Docker

### 한 줄 설명
**프로그램을 "상자(컨테이너)"에 담아서, 누구 PC에서든 똑같이 실행하게 해 주는 도구**입니다.
PostgreSQL을 각자 설치하지 않아도, 명령 한 줄로 같은 버전이 뜹니다.

### 용어 3개
| 용어 | 뜻 | 비유 |
| --- | --- | --- |
| 이미지(image) | 실행 준비가 끝난 프로그램 묶음 | 설치 파일 |
| 컨테이너(container) | 이미지를 실제로 실행한 것 | 실행 중인 프로그램 |
| compose | 여러 컨테이너를 한 번에 띄우는 설정 (`compose.yml`) | 실행 목록 |

### 자주 쓰는 명령
| 하고 싶은 것 | 명령 |
| --- | --- |
| DB만 켜기 | `docker compose up -d` |
| 전부 켜기 (DB+백엔드+프론트) | `docker compose --profile app up -d --build` |
| 끄기 | `docker compose --profile app down` |
| 지금 뭐가 떠 있나 | `docker compose ps` |
| 로그 보기 (예: 백엔드) | `docker compose logs -f backend` |
| DB 데이터까지 지우고 처음부터 | `docker compose --profile app down -v` ⚠️ 데이터 삭제 |

Docker Desktop 화면의 **Containers** 탭에서도 켜고, 끄고, 로그를 볼 수 있습니다.

### DB 접속 (DBeaver)
- Host `localhost`, Port **5433**, Database `team3`, User `team3`, Password `team3-local-only`
- 5432가 아니라 **5433**입니다. 내 PC에 PostgreSQL이 이미 깔려 있어도 충돌하지 않게 하려고요.
- 이 비밀번호는 내 PC 안에서만 쓰는 연습용입니다. 실제 서버에는 `.env`로 다른 값을 씁니다.

---

## 4. CI (자동 검사)

### 한 줄 설명
**PR을 올리면 GitHub가 자동으로 "빌드되나? 테스트 통과하나?"를 검사해 주는 것**입니다.

### 팀원이 할 일
- **설치·설정할 것: 없음.** 저장소에 `.github/workflows/ci.yml` 파일 하나만 있으면 됩니다.
- PR을 올리면 자동으로 돌고, PR 화면 아래에 결과가 뜹니다.

### 흐름
```
PR 올림 / PR 브랜치에 push / main에 머지
   ↓
GitHub가 ci.yml을 읽음
   ↓
GitHub 서버의 빈 컴퓨터에서 (내 PC 아님)
   ├─ backend : Java 설치 → 컴파일 → 테스트
   ├─ frontend: Node 설치 → 라이브러리 설치 → 규칙 검사 → 테스트 → 빌드
   └─ docker  : (위 둘이 성공하면) Docker 이미지가 만들어지는지 확인
   ↓
PR 화면에 ✅ 성공 또는 ❌ 실패
```

### ❌가 뜨면
1. PR 화면에서 ❌ 옆 **Details** 클릭
2. 빨간 줄로 표시된 단계를 펼쳐서 오류 메시지 확인
3. 내 PC에서 고치고 같은 브랜치에 다시 push → 자동으로 다시 검사
4. 모르겠으면 오류 메시지를 캡처해서 팀 채널에

### push 전에 내 PC에서 먼저 확인 (CI와 같은 검사)
```powershell
cd backend;  .\gradlew.bat test
cd frontend; npx oxlint . ; npx eslint . ; npx prettier --check src/ ; npx vitest run
```
코드 모양 오류(prettier)가 나면 `npm run format`을 실행하면 자동으로 고쳐집니다.

---

## 5. 백엔드 (Spring Boot)

### 한 줄 설명
**Java로 API 서버를 쉽게 만드는 프레임워크**입니다. 화면이 `/api/...`로 요청하면 응답(JSON)을 돌려줍니다.

### 지금 있는 코드 (예시 하나)
```
backend/src/main/java/com/sfaas3/team3/
├─ Team3Application.java     프로그램 시작점 (main). 고칠 일 거의 없음
└─ health/                   예시 기능: "서버와 DB가 살아 있나?"
   ├─ HealthController.java  요청을 받는 곳: GET /api/health
   ├─ HealthResponse.java    응답 모양 (DTO): { status, db, dbTime }
   ├─ DbClock.java           "DB 시각 읽기" 약속 (인터페이스)
   └─ JdbcDbClock.java       실제로 DB에 SELECT now() 하는 곳
```

### 새 기능을 만들 때 (예: 설비 equipment)
```
backend/src/main/java/com/sfaas3/team3/equipment/
├─ EquipmentController.java   요청 받기 (URL, 파라미터)
├─ EquipmentService.java      업무 규칙 (트랜잭션은 여기)
├─ EquipmentRepository.java   DB 읽기/쓰기
└─ dto/                       요청·응답 모양
```
**규칙:** Controller → Service → Repository 순서로만 부릅니다. (AGENTS.md §5)
기능별로 폴더(패키지)를 하나씩 만듭니다. 폴더 이름은 주제가 정해지면 팀이 정합니다.

### 설정
- `application.yml`: DB 주소 등. 비밀번호는 환경 변수로 받습니다(코드에 직접 쓰지 않음).
- **DB 응답 제한 5초:** DB가 5초 동안 응답하지 않으면 커넥션을 끊고 오류를 냅니다(#32). 바꾸려면 환경 변수 `DB_SOCKET_TIMEOUT_SECONDS`(초)를 씁니다. Docker로 띄운 백엔드에도 `compose.yml`이 이 변수를 넘깁니다.
  - 마이그레이션에는 걸리지 않습니다. `application.yml`의 `spring.flyway.user`가 Flyway 연결을 따로 만들기 때문입니다. **이 두 줄을 지우지 마세요.** 지우면 긴 마이그레이션이 도중에 끊기고 앱이 켜지지 않습니다(측정: 7초 마이그레이션이 5.1초에 끊김).
  - 끊긴 마이그레이션은 되돌려집니다. 서버가 하던 일이 끝난 뒤 다시 실행하면 됩니다.
  - 자세한 값과 한계: `docs/measure/32-db-stall.md`

---

## 6. 프론트엔드 (Vue)

### 한 줄 설명
**화면을 "부품(컴포넌트)" 단위로 만드는 도구**입니다. `.vue` 파일 하나가 부품 하나입니다.

### 지금 있는 코드
```
frontend/src/
├─ main.js                    시작점. 고칠 일 거의 없음
├─ App.vue                    가장 바깥 화면
├─ api/health.js              ★ 백엔드 API 호출은 api/ 폴더에만
├─ components/HealthStatus.vue  예시 부품: API·DB 상태 표시
├─ router/index.js            페이지 주소(/dashboard 등) 목록
└─ __tests__/App.spec.js      화면 테스트
```

### .vue 파일 모양
```vue
<script setup>   // 데이터와 동작 (JavaScript)
</script>

<template>       <!-- 화면 모양 (HTML) -->
</template>

<style scoped>   /* 꾸미기 (CSS) */
</style>
```

### 백엔드와 연결되는 방법
- 개발 중: 화면(5173)이 `/api/...`로 요청하면, Vite가 백엔드(8080)로 넘겨 줍니다 (`vite.config.js`의 proxy).
- 시연(Docker): nginx가 같은 일을 합니다 (`nginx.conf`).
- 그래서 코드에는 `fetch('/api/health')`처럼 **주소 앞부분 없이** 씁니다.

### VS Code 확장
`frontend` 폴더를 열면 "추천 확장 설치" 알림이 뜹니다. 설치하세요. (Vue - Official, ESLint, Prettier 등)

---

## 7. 내 작업을 올리는 순서

```powershell
git switch main
git pull                                  # 1) 최신 main 받기
git switch -c feat/T3-12-equipment-list   # 2) 브랜치 만들기 (Jira 키 넣기)
# ... 코드 작성 + 테스트 작성 ...
cd backend; .\gradlew.bat test            # 3) 내 PC에서 테스트
git add .
git commit -m "feat: T3-12 설비 목록 API"  # 4) 커밋
git push -u origin feat/T3-12-equipment-list   # 5) 올리기
```
6) GitHub에서 **Compare & pull request** → 양식 채우기 → 리뷰어 지정
7) ✅ CI 통과 + 리뷰 1명 승인 → **Squash and merge**
8) Jira 이슈를 **완료**로

**하지 말 것:** main에 직접 push, 리뷰 없이 내 PR 머지, 이미 올린 브랜치에 force push

---

## 8. 자주 막히는 곳

| 증상 | 해결 |
| --- | --- |
| `docker` 명령을 찾을 수 없음 | Docker Desktop을 실행하고 `Engine running` 확인 |
| `port is already allocated` (5173, 8080, 5433) | 그 포트를 쓰는 다른 프로그램(다른 `npm run dev`, 다른 컨테이너)을 끔 |
| 5173에 엉뚱한 Vue 화면("You did it!" 등)이 보임 | 다른 `npm run dev`(연습 프로젝트)가 같은 포트를 쓰는 중. 그 터미널에서 Ctrl+C 후 새로고침. 급하면 http://127.0.0.1:5173 |
| 화면에 `DB: DOWN` | DB가 아직 준비 중. 10초 뒤 "다시 확인". 계속이면 `docker compose ps`로 db가 떠 있는지 확인 |
| 화면에 `API: 연결 실패` | 백엔드가 안 떠 있음. IntelliJ 실행 상태나 `docker compose logs backend` 확인 |
| `gradlew` 첫 실행이 오래 걸림 | Gradle을 내려받는 중. 정상 |
| `JAVA_HOME` 오류 | JDK 21 설치 후 IntelliJ 재시작 |
| `Unsupported class file major version 69`(또는 71), `Incompatible Gradle JVM` | Gradle이 JDK 25 이상으로 돌고 있음. IntelliJ: Settings → Build Tools → Gradle → Gradle JVM → Download JDK → 21(Temurin), 위치는 한글 없는 경로(예: `C:\study\jdks\temurin-21`). 터미널: Gradle 사용자 폴더의 `gradle.properties`에 `org.gradle.java.home=C:/study/jdks/temurin-21` |
| 테스트에서 `GradleWorkerMain`을 찾을 수 없음(깨진 한글 메시지) | Windows 사용자 폴더 이름에 한글이 있으면 생긴다. Gradle 사용자 폴더를 한글 없는 곳으로: PowerShell `[Environment]::SetEnvironmentVariable("GRADLE_USER_HOME", "C:\study\gradle-home", "User")` 후 터미널·IntelliJ 재시작. IntelliJ의 Gradle user home도 같은 경로로 |
| `npm ci` 오류 | `node -v`가 24인지 확인. `frontend` 폴더 안에서 실행했는지 확인 |
| CI만 실패하고 내 PC에서는 됨 | 커밋 안 한 파일이 있는지 `git status` 확인 |

그래도 안 되면: **무엇을 했는지 + 오류 화면 캡처**를 팀 채널에 올리세요.
