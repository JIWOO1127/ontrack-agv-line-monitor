# tools

개발·시험·배포를 돕는 도구를 둔다. 제품 코드(백엔드·FMS·화면·시뮬레이터)는 여기 없다.
명령은 따로 적지 않았으면 저장소 루트에서 실행한다.

| 폴더 | 하는 일 | 언제 쓰나 | 자세히 |
| --- | --- | --- | --- |
| `das/` | 설비 DAS(Node-RED) 통합 Flow와 설치 스크립트 | 생산 시뮬레이터(OPC UA)·실물 PLC·인버터 신호를 MQTT로 보낼 때 | [das/README.md](das/README.md), [설비 DAS 가이드](../docs/guides/equipment-das.md) |
| `master-data/` | 기준정보 엑셀 ↔ JSON 변환, 단방향 순환로 지도 생성 | 기준정보를 고칠 때 | [master-data/README.md](master-data/README.md) |
| `replay/` | fixture 시나리오대로 MQTT 메시지를 보내는 재생기 | 설비 DAS·AGV 없이 수집과 화면을 시험할 때 | [replay/README.md](replay/README.md) |
| `loadtest/` | 복제 장비를 얹어 수집 경로 부하를 재는 도구 | 큰 공장 규모를 버티는지 잴 때 | [loadtest/README.md](loadtest/README.md) |
| `local/` | 로컬 시험 데이터 초기화 스크립트(Windows) | 격리 로컬 스택을 처음 상태로 돌릴 때 | [local/README.md](local/README.md) |
| `dev-ai/` | 가짜 모드 화면에 로컬 AI 해석을 붙이는 개발용 연결 | 서버 없이 AI 보고서 해석 화면을 볼 때 | [dev-ai/README.md](dev-ai/README.md) |
| `offline-ai/` | 인터넷 없는 PC용 이미지 묶음 만들기·설치 | 오프라인 PC에 배포할 때 | [offline-ai/README.md](offline-ai/README.md) |
| `plan-it/` | 투입 계획 HTTP 통합 시험 스크립트(`plan-it-http.sh`) | 업로드 → 재업로드 → 실패 CSV → 발행 순서를 한 번에 확인할 때 | 아래, [T3-11 계획](../docs/plan/T3-11-plan-it.md) |

## plan-it

README가 따로 없어서 여기 적는다. 실행한 사람의 사번·비밀번호는 환경 변수로만 넘기고 결과 파일에는 남기지 않는다.

```bash
# 저장소 루트, Git Bash. 값은 직접 넣는다(커밋하지 않는다)
export T3_IT_OPERATOR_NO=...
export T3_IT_OPERATOR_PASSWORD=...
BASE_URL=http://localhost:8080 bash tools/plan-it/plan-it-http.sh
```

입력 CSV는 `docs/design/fixtures/plan/plan-it-ok.csv`(정상), `plan-it-invalid.csv`(실패)다.

## 시험

Python 도구는 폴더마다 unittest가 있다.

```bash
python -m unittest discover -s tools/replay -v
python -m unittest discover -s tools/master-data -v
python -m unittest discover -s tools/loadtest -v
```

## 주의

- `das/ontrack-das-integrated.json`은 설비 DAS 담당만 고친다([AGENTS.md](../AGENTS.md) §7·§10). 비밀값은 환경 변수로 넣고 `flows_cred.json`은 커밋하지 않는다.
- 도구가 만든 측정 기록·로그·녹화 파일은 저장소에 넣지 않는다. 결과는 `docs/measure/`에 요약한다.
