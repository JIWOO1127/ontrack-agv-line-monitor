# T3-11 기준정보 조회 API · 프론트 연동

3D 관제 화면에서 구역·설비 배치와 이동 경로를 그리는 데 사용하는 기준정보 조회 API입니다.

## 요청

- `GET /api/master-data/{sheet}`
- `OPERATOR`와 `ADMIN` 모두 로그인 세션 쿠키로 조회할 수 있습니다. GET 요청에는 CSRF 헤더가 필요 없습니다.
- 현재 허용 시트는 `zones`, `stations`, `nodes`, `edges`, `routes`, `equipment`, `agvs`, `specs`, `codes`, `routing`, `settings`입니다. 경로에는 영문 키를 그대로 사용합니다.
- `routing`은 차량 카드와 라인 흐름에서 사용하는 공정 순서를 제공합니다. `settings`는 운영 기준 시트 전체를 반환합니다. 현재 화면은 여러 항목을 읽으며, 택트와 통신 끊김 기준은 각각 `정격 택트`, `현재 택트 (약)`, `통신 끊김 판정 시간` 행의 `value`와 `unit`을 사용하면 됩니다.

## 응답

`GET /api/master-data/zones`의 `200 OK` 응답에서 M1 배치 필드를 발췌했습니다.

```json
{
  "sheet": "zones",
  "sheet_name": "구역",
  "rows": [
    {
      "zone_id": "M1",
      "zone_name": "도어 탈거",
      "zone_type": "컨베이어",
      "x": 16.4,
      "y": 1.4,
      "w": 17.2,
      "h": 10
    }
  ]
}
```

- `sheet`는 요청에 사용한 영문 키이고 `sheet_name`은 화면에 표시할 시트명입니다.
- `rows`의 행 필드명은 기준정보 JSON을 따릅니다. 값이 없는 셀은 `null`입니다. `columns`는 응답에 없으므로 속성 순서 대신 필드명으로 읽어 주세요.

| 상황 | HTTP | 응답 |
| --- | --- | --- |
| 조회 성공 | 200 | `{sheet, sheet_name, rows}` |
| 유효한 시트에 데이터가 없음 | 200 | `rows: []` |
| 로그인하지 않았거나 세션 만료 | 401 | `UNAUTHENTICATED` |
| 알 수 없거나 공개하지 않는 시트 | 404 | `NOT_FOUND` |

오류에는 공통 형식 `{status, code, message, errors, ts}`를 사용합니다.

## 3D 연동 확인

1. 현재 프론트는 `{sheet, sheet_name, rows}`를 그대로 읽습니다.
2. 프론트에서 서버에 연결해 원본 좌표로 3D 배치를 확인했습니다. `x`와 `w`는 가로, `y`와 `h`는 평면도 세로(깊이)입니다. M1의 `y`는 `1.4`입니다(T3-58에서 전체 y −15, 이전 16.4).
3. 서버 모드에서 새로고침한 뒤 브라우저 Network에서 `GET /api/master-data/routing`과 `GET /api/master-data/settings`가 각각 `200`인지 확인합니다. 프론트의 `fallbackSheets`에 두 시트가 없고, 차량 카드의 공정 순서와 운영 기준에 서버 응답 값이 반영되는지도 확인합니다.

[인터페이스 계약](../design/interface.md) · [기준정보 조회와 좌표 매핑](../design/master-data-load.md)
