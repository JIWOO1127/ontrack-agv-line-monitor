# 프론트 구현 요청 안내

2026-11-16, `feat/T3-24-master-data-admin` HEAD `206a82d`의 백엔드 구현과 현재 프론트를 대조해 정리했다. API 호출·응답 변환은 `frontend/src/api/`에 두고 현재 로그인 세션·CSRF·오류 처리를 활용한다.

## 전달할 구현 요청서

| 요청 영역 | 문서 | 현재 요청 |
| --- | --- | --- |
| 기준정보 조회·Excel 다운로드 | [master-data-frontend.md](master-data-frontend.md) | 공개 시트 조회와 ADMIN 다운로드 연결. C04 업로드·행 편집은 서버 준비 상태 반영 |
| 투입 계획·업로드·발행 기록 | [plans-frontend.md](plans-frontend.md) | 기존 `/plans` 화면 재사용, 실제 응답과 오류·발행 후 갱신 확인 |
| 실제 투입·차량 공정 이력 | [input-history-frontend.md](input-history-frontend.md) | `/history` 차량 목록·상세와 기존 VehicleCard 연결 |
| 관리자 권한·사용자 관리 C03 | [admin-users-frontend.md](admin-users-frontend.md) | 기존 요청서 보완. ADMIN 메뉴·직접 진입 검사와 `/api/users` 연결 |

API 상세는 [인증·사용자](auth.md), [기준정보 조회](master-data.md), [투입 계획](plans.md), [차량·추적](tracking.md)를 함께 참고한다. [기준정보 관리 API](master-data-admin.md)는 준비 중인 기능의 초안이다.

## 현재 지원 범위

| 영역 | 구현되어 연결 가능한 기능 | 추가 백엔드 구현이 필요한 기능 |
| --- | --- | --- |
| 기준정보 | 공개 11개 시트 GET, 16개 시트 XLSX 내보내기 | Excel 업로드, 행 편집, 버전 목록·변경 통지 |
| 투입 계획 | CSV 검증·저장·목록·발행 | 계획 행 상세 조회, 실제 투입·완료 진행률 집계 |
| 투입 이력 | 차량 전체 목록·상세의 공정 기록 | 서버 기간 검색·필터·페이지 조회 |
| 사용자 관리 | OPERATOR 계정 목록·발급·활성 상태 변경, 세션 회수 | 감사 로그 저장·조회 |

기준정보 업로드 C04는 2026-11-19 완료 목표다. 감사 로그 조회 `GET /api/audit-logs`와 계획 발행·기준정보 반영·사용자 변경 기록은 현재 추가 서버 구현이 필요하다. 프론트에서는 이 상태를 표시하고 실제 API가 추가되면 연동한다. [요구사항](https://sfaas3-team3.atlassian.net/wiki/spaces/T3/pages/5603329/1116)

## 프론트 개발자에게 전달할 요청 문구

아래 문구를 문서 경로와 함께 전달하면 된다.

> 현재 백엔드 구현 기준으로 프론트 연동 요청서를 `docs/api/`에 정리했습니다. `docs/api/frontend-requests.md`에서 전체 범위를 확인해 주세요.
>
> 기준정보는 `docs/api/master-data-frontend.md`, 투입 계획·발행 기록은 `docs/api/plans-frontend.md`, 실제 투입·차량 공정 이력은 `docs/api/input-history-frontend.md`를 기준으로 구현 부탁드립니다. 관리자 권한·사용자 관리는 기존 `docs/api/admin-users-frontend.md`를 보완했으니 해당 문서를 이어서 사용해 주세요.
>
> 기존 `frontend/`의 API 모듈·응답 매퍼·로그인·CSRF 처리를 재사용하고, 이미 있는 `/plans`와 차량 상세 카드는 필요한 부분을 연결해 주세요. 관리자 기능은 메뉴와 직접 URL 진입 모두 ADMIN 권한을 확인해 주세요.
>
> 현재 서버에서 기준정보 조회·Excel 다운로드, 계획 CSV 업로드·발행, 차량 목록·공정 상세, 사용자 관리 API를 사용할 수 있습니다. C04 Excel 업로드는 11/19 완료 목표이며, 업로드·행 편집·버전 통지·감사 로그는 준비 중 상태를 화면에 반영해 주세요. 계획 진행률과 이력 서버 검색·페이징도 추가 계약이 필요합니다.
>
> 각 문서의 완료 확인 항목을 따라 정상 응답·빈 목록·권한·검증 오류·중복 요청·통신 실패를 확인하고, API 추가가 필요한 부분은 백엔드 담당자에게 알려 주세요.

## 검증 범위

문서의 API와 필드는 현재 소스·기존 테스트 코드와 대조했다. 현재 `frontend/`에서 기준정보·계획·응답 매퍼·HTTP·세션·라우터 테스트를 실행해 **6개 파일, 61개 테스트 통과**를 확인했다. `frontend/`에서 실행한 명령은 아래와 같다.

```powershell
node node_modules/vitest/vitest.mjs run src/api/__tests__/masterData.spec.js src/api/__tests__/plans.spec.js src/api/__tests__/mappers.spec.js src/api/__tests__/http.spec.js src/stores/__tests__/session.spec.js src/router/__tests__/router.spec.js
```

문서에 제시한 신규 화면의 브라우저 동작과 실제 서버 요청 검증은 실행하지 못함.
