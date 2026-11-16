# T3-23·T3-24 기준정보 화면 프론트 구현 요청서

2026-11-16, `feat/T3-24-master-data-admin` HEAD `206a82d`의 컨트롤러·서비스·DTO와 `frontend/`를 대조했다. 관리 화면 `/admin`의 기준정보 탭과 기존 3D 기준정보 조회 연동을 대상으로 한다.

관련 문서는 [기준정보 조회 API](master-data.md), [관리 API 초안](master-data-admin.md), [관리자 권한 요청서](admin-users-frontend.md)다. 화면 요구는 Confluence 관리 화면을 따른다. [OnTrack 화면 설계서 §6](https://sfaas3-team3.atlassian.net/wiki/spaces/T3/pages/4915235/OnTrack)

## 1. 현재 연결할 API와 준비 중인 기능

| 기능 | 현재 백엔드 | 프론트 요청 |
| --- | --- | --- |
| 시트별 기준정보 조회 | 구현, 로그인 필요 | 관리 탭에서 시트 선택·표 조회·재조회 |
| 16개 시트 Excel 다운로드 | 구현, ADMIN 전용 | 다운로드 버튼과 성공·실패 처리 |
| Excel 업로드 C04 | 준비 중, 목표 2026-11-19 | 화면 틀·파일 선택·검증 결과 영역 준비. 서버 연동은 업로드 API 구현 후 진행 |
| AGV·설비 행 추가·수정·삭제 | 준비 중 | 관리 API 초안에 맞춘 준비 중 상태 표시 |
| 버전 목록·변경 통지 | 준비 중 | 현재 조회 응답으로 버전·적용 완료를 추정하지 않도록 준비 중 상태 표시 |

현재 `SecurityConfig`에는 `POST /api/master-data/imports`의 ADMIN 제한이 등록되어 있다. 요청을 처리하는 업로드 컨트롤러·Excel 파서·검증 후 반영 서비스는 추가 구현이 필요하다. ADMIN 요청의 405는 이 단계에서 발생할 수 있다.

## 2. 시트 조회

`GET /api/master-data/{sheet}`는 OPERATOR와 ADMIN이 조회할 수 있다. 관리 메뉴는 ADMIN에게 표시하고, 기존 관제 화면의 기준정보 조회 권한은 OPERATOR도 사용할 수 있게 한다.

| 공개 시트 키 | 화면 이름 |
| --- | --- |
| `zones` | 구역 |
| `stations` | 스테이션 |
| `nodes` | 노드 |
| `edges` | 간선 |
| `routes` | 운반 구간 |
| `equipment` | 설비 |
| `agvs` | AGV |
| `specs` | 사양 |
| `codes` | 공통 코드 |
| `routing` | 라우팅 |
| `settings` | 운영 기준 |

응답 형식 예시이며 행은 설명용 발췌다.

```json
{
  "sheet": "specs",
  "sheet_name": "사양",
  "rows": [
    { "spec_code": "CARGO", "spec_name": "카고", "default_cell": "S2" }
  ]
}
```

- 필드는 기준정보 JSON의 열 이름을 그대로 사용한다. `rows`의 각 행을 필드명으로 읽고 `null`은 빈 값으로 표시한다.
- 응답에는 `columns`가 없다. 표의 열은 시트별 정의 또는 반환된 행들의 키 합집합으로 구성한다. JSON 속성 순서는 화면 계약으로 사용하지 않는다.
- `200`과 `rows: []`는 빈 목록이다. `404 NOT_FOUND`는 조회를 공개하지 않는 시트 또는 잘못된 키다.
- 서버의 시트별 검색·페이지 파라미터는 현재 없다. 필요한 화면 검색은 받은 행을 대상으로 수행한다.
- 시트를 빨리 바꿨을 때 앞선 요청의 늦은 응답이 현재 시트를 덮어쓰지 않도록 처리한다.

현재 REST에서 공개하지 않는 시트는 `tags`, `kits`, `inventory_policy`, `production_plan`, `route_matrix`다. 이 시트들은 Excel 내보내기에 포함된다.

### 기존 코드 재사용

`frontend/src/api/masterData.js`의 `fetchMasterSheets()`·`normalizeSheet()`와 `frontend/src/domain/master/sheetDefs.js`의 시트 정의를 확인한다. 관리 화면에서는 `sheet_name`도 표시할 수 있도록 API 응답의 이름을 보존한다.

현재 `fetchMasterSheets()`는 서버가 404를 반환한 시트를 저장소 사본으로 채우고 `fallbackSheets`에 기록한다. 관리 표는 데이터 출처가 서버인지 사본인지 표시해야 한다. 서버의 실제 적용 상태를 확인할 때는 `request('GET', '/api/master-data/{sheet}')`를 사용하는 조회 함수를 `src/api/`에 두고 404를 표시한다.

`routing`과 `settings`는 현재 공개된 시트다. 서버 모드에서 두 요청이 `200`이고 `fallbackSheets`에 포함되지 않는지 확인한다. 기존 3D 배치·차량 공정 순서·운영 기준은 이 조회 값을 계속 사용한다.

## 3. Excel 다운로드

| 항목 | 값 |
| --- | --- |
| 요청 | `GET /api/master-data/export` |
| 권한 | ADMIN |
| 성공 | `200`, XLSX 바이너리 |
| Content-Type | `application/vnd.openxmlformats-officedocument.spreadsheetml.sheet` |
| Content-Disposition | `attachment; filename="ontrack-master-data.xlsx"` |
| 실패 | 미인증 401, OPERATOR 403, 생성 실패 500. 본문은 공통 JSON 오류 |

프론트 API 모듈에 바이너리 다운로드 처리를 추가하도록 요청한다. 현재 `http.js`의 `request()`는 본문을 text/JSON으로 읽으므로 XLSX에 사용할 때는 `blob()`을 처리하는 API 함수 또는 공통 바이너리 응답 옵션이 필요하다. 세션 쿠키·공통 401 처리·오류 JSON 변환을 함께 연결한다.

버튼 처리 중 중복 요청을 막고, 성공 시 파일 저장을 시작한다. Blob URL을 사용하면 저장 요청 후 URL을 해제한다. 응답 실패는 화면의 다운로드 오류 영역에 표시한다.

내보내기는 서버가 읽는 기준정보 16개 시트를 제공한다. 11개 공개 시트를 프론트에서 합쳐 파일을 만드는 방식으로 구현하면 일부 시트가 누락된다.

## 4. C04 업로드 화면 준비

아래는 서버 구현 후 연동할 요구사항이다. 현재 사용할 수 있는 API 목록은 1~3장에 있다.

1. ADMIN이 `.xlsx` 파일을 선택한다.
2. `FormData`의 `file` 필드로 `POST /api/master-data/imports`에 전달한다. 기존 `request()`의 `form` 옵션으로 CSRF를 처리하고 multipart의 `Content-Type`은 브라우저가 생성하게 한다.
3. 검증 오류를 시트·행·열·사유별로 표에 표시한다. 관리 API 초안은 `errors[{sheet, row, field, reason}]`을 제안한다.
4. 검증에 실패한 경우 현재 기준정보를 유지하고 파일을 수정해 다시 올릴 수 있게 한다.
5. 반영 성공 응답을 받은 후 기준정보를 다시 조회하고 현재 화면에 적용 결과를 표시한다.

검증과 실제 반영의 단계 구분, 성공 응답, 버전 충돌 헤더·오류 코드, 변경 알림 토픽은 백엔드 계약 확정이 필요하다. 다운로드 API의 응답이나 기존 JSON 시작 적재 결과를 업로드 성공 응답으로 사용하지 않는다. 서버 완료 기한은 2026-11-19다. [C04 요구사항](https://sfaas3-team3.atlassian.net/wiki/spaces/T3/pages/5603329/1116)

## 5. 프론트 완료 확인

- [ ] `/admin`에서 ADMIN만 기준정보 관리 메뉴에 접근한다. 직접 URL 진입도 검사한다.
- [ ] 공개 11개 시트의 조회·빈 목록·401·404·통신 실패를 구분한다.
- [ ] `sheet_name`, `null`, 시트별 필드명과 데이터 출처를 표시한다.
- [ ] Excel 다운로드는 ADMIN 성공, OPERATOR 403, 서버 생성 실패를 처리한다.
- [ ] 다운로드한 파일은 서버 응답의 XLSX이며 파일 이름과 16개 시트를 확인한다.
- [ ] 준비 중인 업로드·편집·버전 기능의 화면 상태가 현재 서버 지원 범위를 표현한다.
- [ ] `routing`·`settings`와 기존 3D 조회 연동이 유지된다.

## 6. 확인한 근거

- `backend/src/main/java/com/sfaas3/team3/masterdata/controller/MasterDataController.java`
- `backend/src/main/java/com/sfaas3/team3/masterdata/controller/MasterDataExportController.java`
- `backend/src/main/java/com/sfaas3/team3/masterdata/service/MasterDataQueryService.java`
- `backend/src/main/java/com/sfaas3/team3/masterdata/service/MasterDataExportService.java`
- `backend/src/main/java/com/sfaas3/team3/masterdata/domain/MasterDataSheets.java`
- `backend/src/main/java/com/sfaas3/team3/auth/config/SecurityConfig.java`
- `backend/src/test/java/com/sfaas3/team3/masterdata/MasterDataApiTest.java`
- `backend/src/test/java/com/sfaas3/team3/masterdata/MasterDataExportApiTest.java`

소스와 기존 테스트 코드를 대조한 구현 요청서다. 이번 문서 정리에서 실제 서버의 업로드·다운로드 요청을 실행하지 못함.
