# 개발·발표용 AI 연결 (가짜 모드에서 AI 해석 보기)

가짜 모드(서버 없이 화면만 띄운 상태)에는 AI 해석 서버가 없어서 "AI 해석 만들기"가 503으로 끝난다(고정 문장을 AI 문장처럼 보이지 않으려는 규칙, `docs/api/report-frontend.md` 요청 B).
발표 자료 화면처럼 **가짜 데이터에 대한 실제 AI 문장**이 필요할 때 이 연결을 켠다.

```
가짜 모드 화면(vite dev) ──POST──▶ 개발용 AI 연결 서버(127.0.0.1:8787) ──▶ 로컬 Ollama(qwen3:4b)
                                    └ 실제 백엔드의 해석 서비스(지시문·재시도·"요약에 없는 숫자" 검사)를 그대로 쓴다. DB·로그인·MQTT는 없다.
```

## 준비
- Ollama가 떠 있고 모델이 있어야 한다: `ollama list`에 `qwen3:4b`(또는 `ONTRACK_REPORT_OLLAMA_MODEL`로 고른 모델). 클라우드 모델(`:cloud`)은 거부한다.
- JDK 21 (`docs/GUIDE.md`). 없으면 아래 "JDK 21이 없을 때".

## 켜기 (터미널 두 개)

**1) 개발용 AI 연결 서버**

```powershell
cd backend
.\gradlew.bat -I ..\tools\dev-ai\dev-ai.init.gradle devAiBridge      # macOS/Linux: ./gradlew -I ../tools/dev-ai/dev-ai.init.gradle devAiBridge
```

`개발용 AI 연결 서버: http://127.0.0.1:8787/api/reports/interpretations …`가 나오면 된다. 끄려면 Ctrl+C.

**2) 화면 (개발 서버)**

```powershell
cd frontend
$env:VITE_AI_URL = 'http://127.0.0.1:8787/api/reports/interpretations'    # bash: VITE_AI_URL=http://127.0.0.1:8787/api/reports/interpretations npm run dev
npm run dev
```

## 화면에서
1. 로그인(가짜 모드 안내대로) 후 헤더 **'가짜 데이터' 메뉴에서 "오늘 근무 시작부터"**를 고른다(차량이 충분히 쌓여야 보고서에 값이 나온다).
2. 보고서 탭(관제 근무 정리·공정 병목·일일 실적·교대 인수인계·공정 품질)에서 **"AI 해석 만들기"**. 4B 모델이라 5~10초 걸린다.
3. 결과가 짧거나 확인 항목이 해석 문장을 반복하면 "AI 해석 다시 만들기"를 누른다(작은 모델이라 매번 조금씩 다르다).

## 설정 (환경 변수, 개발용 AI 연결 서버)
| 이름 | 기본 | 뜻 |
| --- | --- | --- |
| `DEV_AI_PORT` | `8787` | 서버 포트. 바꾸면 `VITE_AI_URL`도 맞춘다 |
| `ONTRACK_REPORT_OLLAMA_URL` | `http://127.0.0.1:11434` | Ollama 주소 |
| `ONTRACK_REPORT_OLLAMA_MODEL` | `qwen3:4b` | 모델 |
| `ONTRACK_REPORT_OLLAMA_TIMEOUT_SECONDS` | `120` | 한 번 부를 때 기다리는 시간 |
| `DEV_AI_JAVA_HOME` | (없음) | 이 자바로 서버를 실행(아래) |

## JDK 21이 없을 때
`DEV_AI_JAVA_HOME`에 JDK 21 이상 위치를 주면 그 자바로 실행한다. 컴파일(`--release 21`)은 Gradle이 쓰는 JDK가 21 이상이어야 한다.
이 PC(JDK 17·25)에서는 컴파일과 시험을 JDK 25로 돌리는 별도 초기화 스크립트를 `-I`로 하나 더 줘서 썼다(저장소에는 없다).

## 안전장치
- **개발 서버에서만 켜진다.** 화면의 `VITE_AI_URL`은 `import.meta.env.DEV`일 때만 쓰이고, 배포 빌드(`npm run build`)에서는 값이 있어도 꺼진다. 서버 모드(`VITE_API_MODE=server`)에서는 쓰지 않고 실제 API를 부른다.
- 서버는 `127.0.0.1`에서만 열고, 화면 출처가 `localhost`·`127.0.0.1`일 때만 CORS를 허용한다.
- 코드는 백엔드 **테스트 소스**(`backend/src/test/java/com/sfaas3/team3/report/dev/DevAiBridge.java`)에 있어 배포물에 들어가지 않는다. `build.gradle`은 건드리지 않고, 실행할 때만 이 폴더의 초기화 스크립트로 `devAiBridge` 작업을 더한다.
- 화면에는 지금처럼 "가짜 모드 데이터 (실제 운영 값 아님)"가 계속 표시된다. 발표 자료에 쓸 때 이 AI 문장이 **가짜 데이터에 대한 로컬 모델 초안**임을 같이 밝힌다.

## 알아 둘 점
- 4B 모델이라 구역 이름을 잘못 읽거나, 확인 항목이 해석을 반복하거나, 지시문에 없는 숫자를 만들 수 있다. 숫자는 화면의 "요약에 없는 숫자 — 확인 필요" 표시로 일부 잡힌다.
- 모델이 해석 대신 지시문을 베끼거나 빈 해석을 내면 서버가 최대 3번까지 다시 부르고, 그래도 안 되면 503으로 알린다. 응답 지침 문구(`ReportInterpretationProfile.prompt`)는 실제 요약으로 8번씩 돌려 고른 것이라, 바꾸려면 다시 돌려 본다.
