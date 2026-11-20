# OnTrack 오프라인 배포

인터넷에 연결된 빌드 PC에서 PowerShell로 `./tools/offline-ai/export.ps1 -OutputDirectory ./tmp/offline`을 실행한다. 생성된 `ontrack-offline-images.tar`의 SHA-256을 확인한다. 이미지에는 OnTrack, FMS, PostgreSQL, MQTT 브로커, eSpeak NG, Ollama 및 `qwen3:4b` 모델이 들어간다.

설치 PC에 이 저장소의 배포 구성과 `docs/design/master-data`를 함께 전달한다. 전용 `.env`에 DB 설정과 최초 관리자 정보를 넣는다. 아래 명령은 저장소 루트에서 실행한다.

```powershell
docker load -i ontrack-offline-images.tar
docker compose -f compose.yml -f tools/offline-ai/compose.offline.yml --profile app up -d --no-build --pull never
```

Ollama는 Compose 내부 네트워크에서 백엔드와 연결된다. 설치 PC의 사내망 접근 정책에 맞춰 방화벽을 구성한다. CPU에서 처음 모델을 읽을 때 시간이 걸릴 수 있으며 화면은 그동안 앱에 포함된 번역을 표시한다. 로그는 `docker compose -f compose.yml -f tools/offline-ai/compose.offline.yml --profile app logs backend ollama`로 확인한다.

설치 검증은 인터넷을 차단한 상태에서 일본어·중국어 화면 전환, UI 번역 API 응답, AGV 통신 끊김 경보 WAV와 재생을 확인한다.
