# docs

OnTrack의 설계·결정·API·계획·측정 문서를 둔다. 처음이면 [GUIDE.md](GUIDE.md)부터 본다.

## 먼저 볼 것

| 문서 | 내용 |
| --- | --- |
| [GUIDE.md](GUIDE.md) | 처음 하는 사람용 실행법, 폴더 지도, 막힐 때 해결법 |
| [design/interface.md](design/interface.md) | **인터페이스 계약.** MQTT 토픽·메시지·QoS·REST 약속. 모든 모듈이 이 문서를 따른다 |
| [requirements.md](requirements.md) | 요구사항 명세서 |
| [adr/README.md](adr/README.md) | 기술 결정 목록(ADR 0001~0023)과 상태 |

## 폴더 지도

```
docs/
  GUIDE.md          처음 하는 사람용 가이드
  requirements.md   요구사항 명세서
  test-env.md       로그인·사용자 발급 테스트 환경(compose.test.yml)
  adr/              기술 결정 기록. 바꾸려면 새 ADR을 쓴다
  api/              REST API 명세(백엔드·화면 요청), openapi/
  design/           인터페이스 계약, 설계 문서, 기준정보, 공유 fixture
    master-data/       기준정보 JSON 원본(시험 기본값)
    master-data-loop/  단방향 순환로 지도(실행 기본값, 직접 고치지 않고 생성)
    fixtures/          모듈이 같이 쓰는 예시 메시지
  guides/           실행·운영 가이드(설비 DAS, 로컬 데모, 생산 체크포인트)
  sdd/              작업별 plan.md·decision.md (T3-8 기준 구현)
  plan/             진행 중이거나 끝난 큰 작업의 계획 파일, DB 변경안(*.sql), archive/
  measure/          측정 결과(방법·환경·숫자)
  media/            시연 영상, 최종 발표 슬라이드, README 이미지
```

## 어디에 쓰나

| 쓰려는 것 | 위치 | 규칙 |
| --- | --- | --- |
| 메시지·토픽·REST 형식 변경 | `design/interface.md` | 담당끼리 합의 뒤 PR. 바꾼 줄과 날짜를 문서 위 "변경"에 적는다 |
| 기술 선택과 그 이유 | `adr/NNNN-*.md` | [0000-template.md](adr/0000-template.md) 형식. 목록(`adr/README.md`)도 같이 고친다 |
| API 추가·변경 | `api/` | API가 바뀌면 같은 PR에서 고친다([AGENTS.md](../AGENTS.md) §14) |
| 큰 작업의 계획 | `plan/<이슈 키>.md` | 목표·바꿀 파일·순서·테스트·진행 상황(AGENTS.md §13) |
| DB 스키마 변경안 | `plan/<이슈 키>-*.sql` | AI는 변경안만 만들고 사람이 검토해 마이그레이션으로 옮긴다(AGENTS.md §10) |
| 측정 결과 | `measure/<이슈 키>-*.md` | 직접 잰 값만 쓰고 (측정)·(계산)을 표시한다. 방법과 환경을 같이 적는다(AGENTS.md §11) |

## 숫자 표시

문서의 숫자에는 출처를 붙인다.

- **(측정):** 직접 잰 값. 방법과 환경이 함께 적혀 있다.
- **(계산):** 측정값으로 계산한 값.
- **설정·가정:** 코드나 기준정보의 기본값, 현업 확인 전 가정값.
- **확인 필요:** 아직 확인하지 못한 것.

## 기준정보를 고칠 때

원본은 저장소 JSON(`design/master-data/`)이다. 엑셀로 고쳤으면 [tools/master-data](../tools/master-data/README.md)로 JSON에 반영하고, 순환로 지도는 생성기로 다시 만든다(`master-data-loop/README.md`).
