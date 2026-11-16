# T3-11 기준정보 Excel 내보내기

## 목표와 근거

- 현재 브랜치 `feat/T3-11-master-data-excel-import`에서 활성 기준정보를 XLSX로 다운로드한다.
- 확인: AGENTS.md, Jira T3-11(2026-11-16 조회), `docs/design/interface.md`, [OnTrack 화면 설계서](https://sfaas3-team3.atlassian.net/wiki/spaces/T3/pages/4915235/OnTrack) §6·§8.
- Jira에는 M7을 포함한 화면 API 업무만 있고 Excel 내보내기 세부 계약은 없다. 화면의 관리 메뉴는 ADMIN 전용이며 내보내기 버튼·시트 범위는 명시되어 있지 않다.

## 변경과 순서

1. API 인증·권한·응답 및 XLSX 내용 테스트를 먼저 실패시킨다.
2. 공용 MasterDataQueryService를 재사용하는 내보내기 서비스, 별도 컨트롤러, ADMIN 보안 규칙을 추가한다.
3. JSON의 `columns` 메타데이터로 고정된 열 순서를 정의하고 활성 reader에서 행을 읽는다.
4. 관련 백엔드 테스트 및 기존 Python 변환기 왕복 검증, DB 변경값 내보내기를 검증한다.

## 제안 결정 (프론트 합의 전)

- 경로 `GET /api/master-data/export`, 최소 권한 ADMIN.
- 내보내기는 9개 공개 조회 시트와 별개로 원본 16개 전체. 기존 변환기가 16개를 요구하므로 전체 편집·재사용에 적합하다. 확정 계약으로 간주하지 않는다.
- 시트 순서는 MasterDataSheets.ALL(의존성 기준 적재 순서), 이름은 해당 sheetName, 열은 원본 columns, 행은 공용 reader 순서(DB row_no).
- Java Excel 라이브러리와 Java 업로드 파서는 현재 없다. 셀 값만 담는 제한된 XLSX를 JDK ZIP/XML로 생성한다. 새 의존성·build.gradle 변경 없음. 스타일·수식 계산·원본 문서 꾸밈 복원은 범위 밖.
- 업로드 API는 계약만 있고 아직 미구현이다. 기존 `tools/master-data/xlsx2json.py`로 호환성을 검증하되 서버 업로드 왕복 완료로 간주하지 않는다.

## 검증과 진행

- API: 401/403/200, MIME, attachment 파일명, 반복 요청.
- XLSX: 16개 시트·메타데이터·모든 원본 행, 숫자/문자열/null, 앞자리 0, `=` 문자열.
- DB: 원본 JSON과 다른 저장값이 파일에 반영되는지.
- 실패 먼저 확인: 서비스 없음 컴파일 실패, API 구현 전 OPERATOR/ADMIN 요청의 404 실패, CRLF 보존 실패를 확인한 뒤 구현·수정했다.
- JDK 21에서 `cd backend; ./gradlew.bat test --console=plain`: 334개 통과, 실패·건너뜀 0. DB 검증은 일회용 `postgres:17` 컨테이너의 `T3_IT_DB_URL`로 실행했다. 프로젝트 DB는 사용하지 않았다. 컨테이너는 검증 뒤 제거했다.
- `python -m unittest discover -s tools/master-data -v`: 21개 통과.
- `python tools/master-data/verify_export.py backend/build/test-exports/master-data.xlsx`: openpyxl로 16개 시트의 순서·헤더·전체 행·셀 타입 일치, 기존 변환기 왕복 일치.
- `git diff --check`: 통과. 별도 Java lint/typecheck 태스크는 없으며 Gradle 컴파일·전체 테스트로 확인했다.

## 전달과 리뷰 대기

- 프론트: 위 제안 경로로 세션 인증 GET → Blob 다운로드. 성공 MIME/파일명과 401/403/500 JSON은 `docs/design/interface.md` 참고.
- 합의 필요: 내보내기 경로·ADMIN 전용·16개 전체 및 적재 순서 적용, 다운로드 파일 수정 후 서버 재업로드 지원 요구 여부.
- 의존성·DB 스키마 변경 없음. `mockup/`, `tmp/`, 프론트 코드 변경 없음.
- 생성기는 값 중심의 최소 XLSX만 지원한다. 메타데이터 변경 시 원본 columns와 함께 변경해야 하며 드리프트 테스트가 이를 검사한다.
- 서버 업로드 파서가 없어 서버 API 왕복은 검증하지 못했다. Python 변환기 호환성만 확인했다.

## 변경 파일

- `backend/src/main/java/com/sfaas3/team3/masterdata/controller/MasterDataExportController.java`
- `backend/src/main/java/com/sfaas3/team3/masterdata/service/MasterDataExportService.java`
- `backend/src/main/java/com/sfaas3/team3/auth/config/SecurityConfig.java`
- `backend/src/test/java/com/sfaas3/team3/ApiRoutesTest.java`
- `backend/src/test/java/com/sfaas3/team3/masterdata/MasterDataExportApiTest.java`
- `backend/src/test/java/com/sfaas3/team3/masterdata/MasterDataExportPostgresIntegrationTest.java`
- `backend/src/test/java/com/sfaas3/team3/masterdata/service/MasterDataExportServiceTest.java`
- `tools/master-data/verify_export.py`
- `docs/design/interface.md`
- `docs/plan/T3-11-export.md`
