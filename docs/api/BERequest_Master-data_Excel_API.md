# [BE 요청] 기준정보 Excel 미리보기 API (반영 없이 검사·시트 내용만 돌려받기)

- 요청: FE 성재원 · 2026-11-17
- 관련: Jira T3-40 (FE 기준정보 탭 2D 배치 평면·미리보기, PR #50), C04 Excel 업로드(`POST /api/master-data/imports`, 11/19 목표)
- 문서 위치 제안: `docs/api/master-data-admin.md` 2절 표에 한 줄 + 아래 3.5절

## 왜 필요한가

목업 12 기준정보 화면은 파일을 올리면 **반영하기 전에** 핵심 수치(구역·설비·노드·간선·AGV·사양)를 "지금 → 올린 값"으로 비교하고, 올린 배치를 2D 평면으로 보여 준 뒤 [적용]을 누르게 되어 있습니다.

지금 `imports`는 올리면 바로 반영합니다. 브라우저는 Excel을 읽지 못하므로(라이브러리 추가는 의존성 변경이라 보류), 화면이 올리기 전에 내용을 볼 방법이 없습니다. JSON 파일 미리보기는 화면만으로 만들었고(PR #50), Excel은 서버가 읽어서 돌려줘야 합니다.

## 제안 API

| 메서드 | 경로 | 하는 일 | 권한 |
| --- | --- | --- | --- |
| POST | `/api/master-data/imports?dry_run=true` | `imports`와 **같은 파서·같은 검증**으로 Excel을 읽고 결과만 돌려준다. 반영·버전 증가·변경 알림 없음 | ADMIN |

- 요청: `imports`와 같음. multipart, 필드 이름 `file`.
- 경로를 따로 두고 싶으면 `POST /api/master-data/imports/validate`도 괜찮습니다. 화면은 한 곳만 바꾸면 됩니다.
- **반영 경로와 같은 코드로 읽고 검사해 주세요.** 미리보기는 통과했는데 실제 반영에서 실패하면 화면을 믿을 수 없게 됩니다.

### 성공 `200`

검사 실패도 dry-run에서는 정상 결과이므로 `200`에 `ok: false`로 돌려주는 것을 제안합니다. (`400 VALIDATION_ERROR`로 돌려줘도 화면이 둘 다 처리하겠습니다. 정해 주세요.)

```json
{
  "ok": true,
  "current_version": 12,
  "errors": [],
  "warnings": [{"sheet": "routes", "row": null, "field": null, "reason": "시트가 없습니다 (없어도 됨)"}],
  "sheets": {
    "zones":     {"sheet": "구역",   "columns": ["zone_id", "zone_name", "..."], "rows": [{"zone_id": "IN", "...": "..."}]},
    "nodes":     {"sheet": "노드",   "columns": ["..."], "rows": ["..."]},
    "edges":     {"sheet": "간선",   "columns": ["..."], "rows": ["..."]},
    "equipment": {"sheet": "설비",   "columns": ["..."], "rows": ["..."]},
    "agvs":      {"sheet": "AGV",    "columns": ["..."], "rows": ["..."]}
  }
}
```

- `sheets`: 올린 파일에서 읽은 16개 시트. 모양은 `GET /api/master-data/{sheet}`와 같은 `{sheet, columns, rows}`. 화면은 이것으로 3D와 같은 배치를 계산해 평면과 수치를 그립니다.
- `errors`: `imports` 실패와 같은 모양 `{sheet, row, field, reason}`. `row`는 엑셀 줄 번호.
- `current_version`: 미리보기한 시점의 버전. 화면이 [적용]으로 `imports`를 보낼 때 `If-Match`에 넣어, 그 사이 다른 사람이 바꿨으면 `409`로 막을 수 있게 합니다.

### 실패

| 상태 | code | 경우 |
| --- | --- | --- |
| 400 | `VALIDATION_ERROR` | xlsx가 아님, 시트 이름·머리글을 못 읽음 (`errors`에 이유) |
| 403 | `FORBIDDEN` | ADMIN 아님 |
| 413 | `PAYLOAD_TOO_LARGE` | 파일 크기 제한 초과 (제한값 알려 주세요) |

## 화면이 할 일 (FE, API가 생기면)

1. [Excel 올리기] → dry-run 호출 → 오류 표, 핵심 수치 "지금 → 올린 값", 올린 배치 평면 (PR #50 화면 재사용)
2. 오류가 없을 때만 [적용] 활성 → `POST /api/master-data/imports` (`If-Match: current_version`)
3. [올린 것 버리기]로 취소

## 완료 확인 항목

- [ ] 정상 파일 → `ok: true`, `sheets` 16개, DB·버전 그대로
- [ ] 틀린 파일 → `ok: false`, `errors`가 같은 파일을 `imports`로 보냈을 때와 같음
- [ ] xlsx 아님·빈 파일 → `400`
- [ ] OPERATOR → `403`
- [ ] dry-run 뒤 `GET /api/master-data/versions` 버전이 늘지 않음, 변경 알림 없음
