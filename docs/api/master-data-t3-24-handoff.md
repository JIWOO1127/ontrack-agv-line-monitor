# T3-24 기준정보 관리 연동 인수인계

2026-11-17, `feat/T3-24-master-data-import` 브랜치 기준. **T3-24 전체 완료 판정은 보류한다.** 서버의 Excel 검증·버전 적용, 설비·AGV 삭제 보호, 기준정보 감사 조회는 구현되어 있다. FE에서 이 계약을 사용하도록 연결해야 하며, 행 추가·수정과 버전 목록, MQTT 소비자 연동, DB 배포 승인 작업이 남아 있다.

[Jira T3-24](https://sfaas3-team3.atlassian.net/browse/T3-24) · [FE 미리보기 PR #50](https://github.com/sfaas3-team3/sfaas3-team3/pull/50) · [관리 API 명세](master-data-admin.md) · [인터페이스 계약](../design/interface.md) · [서버 작업 계획](../plan/T3-24.md)

## 구현 검토 요약

| 요청 | 확인 결과 | 완료 조건 |
| --- | --- | --- |
| Excel 검증 전용·반영 | ADMIN용 두 경로가 파서·검증기를 공유한다. 검증만 하면 시트와 버전을 읽고 저장·알림을 건드리지 않는다. 실제 적용은 버전 비교, 무변경 판단, 교체를 저장소에서 원자적으로 처리한다. | 서버 동작 확인. FE의 16개 시트 미리보기 → 명시적 적용을 실제 서버에서 확인한다. |
| DB 저장·재시작 | `JdbcMasterDataVersionStore`가 최신 버전 스냅샷을 읽고 쓴다. 신규 DB는 시작 JSON으로 한 번 초기화하고 이후 DB 최신을 사용한다. | 버전·감사 스키마 리뷰 후 Flyway로 반영한다. |
| ADMIN 행 편집·삭제 충돌 | 설비·AGV `DELETE`와 참조·작업 중 `409`가 구현됐다. 실제 Excel 적용에도 삭제 보호가 적용된다. | `POST`·`PATCH`·`GET versions`와 실제 화면 연결을 마친다. |
| 알림·재적재 | OnTrack MQTT B안 발행, `/snapshot`, M8·M9 커밋 이벤트 수신 코드가 있다. | FMS·시뮬레이터 구독 및 재조회, FE WebSocket 구독, M8·M9 실시간 동작을 통합 검증한다. |
| 감사 로그 | ADMIN 조회와 기준정보 IMPORT·행 삭제 EDIT가 연결돼 있다. DB 모드에서 기록한다. | 조회 화면을 연결하고 추가·수정이 적용되면 감사 이력도 확장한다. |
| 구간 거리표 | 업로드한 거리표가 간선과 일치하는지 검증한다. | 자동 재계산을 구현하고 거리표를 사용하는 소비자와 결과를 확인한다. |

## 이어서 구현할 순서

1. **FE 기준정보 화면.** Excel 미리보기 → 명시적 적용과 현재 버전을 사용한 행 삭제를 먼저 연결한다. 서버 모드에서 정상 적용·삭제와 `400`·`409` 처리를 확인하면 완료다. `/snapshot`이 제공하는 현재 버전으로 삭제를 연동하는 동안, 버전 이력 화면은 BE 목록 API를 기다릴 수 있다.
2. **BE 기준정보 API·DB.** 행 추가·수정 및 버전 목록을 연결하고, 계산값이 없는 수식 셀을 검증 오류로 처리한다. PostgreSQL에서 변경 이력과 롤백을 검증한다. 버전·감사 스키마는 검토 승인 후 Flyway에 반영한다.
3. **BE·FMS·시뮬레이터 통합.** B안의 스냅샷 인증 범위를 확정한 뒤 소비자를 연결한다. 브로커 재시작을 포함한 시험에서 기존 작업은 이전 버전으로 마치고, 이후 작업과 M8·M9는 최신 버전을 사용하는지 확인한다.

## FE 연동

- [ ] **Excel 적용 차단 해소.** `MasterSheetsTab.vue`는 파일을 선택하면 `importWorkbook(file)`을 바로 호출한다. `masterAdmin.js`의 현재 서버 호출에는 `If-Match`가 없어 서버의 필수 헤더 검사에서 `400`이 된다. 미리보기와 [적용] 요청을 연결하고, FE 요청서의 객체 예시와 현재 서버의 배열 응답 차이를 FE 담당자와 확인한다. [화면 호출부](../../frontend/src/components/admin/MasterSheetsTab.vue) · [API 모듈](../../frontend/src/api/masterAdmin.js)
- [ ] **삭제용 현재 버전 획득.** `AdminView.vue`는 `GET /api/master-data/versions` 결과의 첫 버전에 의존한다. 서버에 그 조회 핸들러가 없어 현재 버전이 `null`이면 삭제 요청에도 `If-Match`가 빠진다. 버전 조회와 이력 조회를 분리해 `/snapshot`의 `version`을 읽거나 버전 목록 API가 붙은 후 연결한다. [관리 화면](../../frontend/src/views/AdminView.vue)

| 기능 | 현재 서버 상태 | FE 작업 및 완료 확인 |
| --- | --- | --- |
| Excel 미리보기 | ADMIN `POST /api/master-data/imports?dry_run=true`. 실제 반영과 같은 파서·검증기를 사용한다. | `masterAdmin.js`에서 `FormData`의 `file`을 보내고 기존 세션·CSRF 처리를 사용한다. 정상 파일은 `200` + `ok:true`와 16개 시트, 규칙 위반은 `200` + `ok:false`와 `errors`를 받는다. 오류·경고와 함께 PR #50의 수치 비교·2D 평면을 표시한다. `ok:false`이면 [적용]을 비활성화한다. |
| Excel 실제 적용 | ADMIN `POST /api/master-data/imports`. 성공 응답은 `{version, applied_at, changed}`다. | [적용]에서 같은 파일과 `If-Match: <current_version>`을 보낸다. `409`로 버전이 어긋나면 같은 파일을 다시 검증하도록 안내한다. `changed:false`이면 화면에 기존 버전을 유지한다. |
| 변경 후 새로고침 | 서버가 `/topic/master-data` WebSocket에 `{version, applied_at}`을 보낸다. | FE의 [실시간 토픽 목록](../../frontend/src/api/realtime.js)에 이 채널이 빠져 있다. 적용 성공 및 알림 수신 시 기준정보 탭과 2D·3D 배치를 갱신하고, 다른 세션의 변경도 반영되는지 확인한다. |
| 설비·AGV 행 삭제 | ADMIN `DELETE /api/master-data/{sheet}/rows/{id}`가 `equipment`, `agvs`에 구현돼 있다. `If-Match` 필수. | 서버 모드에서 삭제 후 새 버전이 반영되는지 확인한다. 참조 중인 설비·작업 중인 AGV의 `409`는 서버 `message`를 표시하고, 버전 충돌이면 최신 데이터를 다시 읽는다. 버전 목록 API가 준비되기 전에는 `GET /api/master-data/snapshot`의 `version`을 사용할 수 있다. |
| 행 추가·수정, 버전 목록 | `POST /api/master-data/{sheet}/rows`, `PATCH /api/master-data/{sheet}/rows/{id}`, `GET /api/master-data/versions` 서버 핸들러가 아직 없다. | 서버 모드 연동은 해당 API가 준비되는 순서에 맞춘다. 버전 목록 화면은 `summary` 사용 여부 확정 후 연결한다. |
| 감사 로그 | ADMIN `GET /api/audit-logs`가 DB 모드에서 기준정보 업로드·행 삭제를 조회한다. 메모리 모드에서는 빈 목록을 반환한다. | 목록 `{items, total}`과 항목의 `actor_id`, `occurred_at`, `action`, `target`, `version`으로 화면을 연결한다. ADMIN 조회, `401`/`403`, 빈 목록을 확인한다. |

- 미리보기의 `sheets`는 **배열**이다. 각 항목은 `{sheet, sheet_name, columns, rows}`이며, 시트 키로 접근하는 기존 미리보기 코드에서는 `sheet`를 키로 변환한다. 구조 오류가 있는 시트는 배열에서 빠질 수 있다. [현재 응답 명세 §3.5](master-data-admin.md) · [FE 요청서](BERequest_Master-data_Excel_API.md)
- 파일 하나는 **5 MiB(5,242,880바이트)**, multipart 요청 전체는 **6 MiB**다. 파일 제한을 넘으면 `413 PAYLOAD_TOO_LARGE`, 빈 파일·손상된 파일·읽을 수 없는 형식은 `400 VALIDATION_ERROR`다. FE에서도 크기를 확인하고 `errors[].sheet`, `row`, `field`, `reason`을 사용해 오류 위치를 표시한다.

## BE·FMS·시뮬레이터 후속 작업

- [ ] **Excel 수식 셀 검증.** 수식에 저장된 계산값이 없을 때 일부 셀이 `null`로 처리된다. 선택 열의 기존 값이 사라질 수 있으므로, 수식 셀과 일반 빈 셀을 구분해 미리보기와 실제 반영 모두 실제 행·열의 검증 오류를 반환하도록 한다. 계산값이 있는 수식과 계산값이 없는 수식을 각각 테스트한다. [Excel 파서](../../backend/src/main/java/com/sfaas3/team3/masterdata/service/MasterDataWorkbookParser.java)
- [ ] **행 편집·버전 목록.** `POST`·`PATCH`에 ADMIN 권한을 적용하고 전체 스냅샷 검증과 `MasterDataVersionStore.apply`를 재사용한다. `EDIT`로 저장하고, 저장소 계약 테스트에 더해 메모리·PostgreSQL에서 실제 행 API, 충돌, 감사 기록을 확인한다. `GET /api/master-data/versions`의 응답과 `summary`를 확정한다. `routing` 행 편집 범위는 팀 결정 사항이다.
- [ ] **MQTT B안 소비자 연동.** OnTrack 쪽에는 커밋 후 `ontrack/v1/master-data/changed`에 `{msg_id, ts, version}`을 QoS 1·retained로 보내는 코드와 `GET /api/master-data/snapshot`이 있다. 발행은 DB 모드에서 동작한다. FMS·시뮬레이터는 시작 시 로컬 JSON을 읽고 있으므로, 서비스 인증·구독·재조회 경로를 연결한다. 중복·역순·재연결과 조회 실패 후 복구를 확인한다. 진행 중인 작업은 기존 버전으로 마치고 새 작업에 새 버전을 사용한다.
- [ ] **스냅샷 조회 권한.** `/snapshot`은 현재 로그인 사용자 공통 규칙을 통해 16개 시트를 제공한다. 일반 시트별 API는 11개만 허용한다. B안 배포 전 전체 스냅샷을 읽을 사용자·서비스의 범위와 인증 방법을 확정하고 권한 테스트를 추가한다. [조회 컨트롤러](../../backend/src/main/java/com/sfaas3/team3/masterdata/controller/MasterDataController.java) · [인가 규칙](../../backend/src/main/java/com/sfaas3/team3/auth/config/SecurityConfig.java)
- [ ] **브로커 재연결.** 발행기가 폴링 중 단절을 관측해야 같은 버전을 다시 발행한다. 폴링 사이에 재연결되고 브로커의 retained 상태가 사라진 경우에도 최신 버전이 다시 발행되도록 연결 복구를 감지하고, 격리 Mosquitto에서 브로커 재시작으로 검증한다. [MQTT 발행 코드](../../backend/src/main/java/com/sfaas3/team3/masterdata/mqtt/MasterDataChangedPublisher.java)
- [ ] **M8·M9 실시간 재적재.** 커밋 이벤트를 받는 재적재 코드는 있으나 두 모듈이 독립적으로 갱신된다. 재적재 오류가 나면 해당 모듈이 이전 데이터를 계속 사용하므로, 모듈별 적용 버전을 확인할 수 있게 하고 실패 후 재시도 및 연속 반영에서 최신 버전으로 수렴하는지 검증한다. M9 판정 주기는 현재 서버를 다시 시작해야 반영된다. 실시간 반영 대상 설정과 재시작이 필요한 설정을 계약에 적는다. [M8 재적재](../../backend/src/main/java/com/sfaas3/team3/masterdata/service/TrackingMasterDataReloader.java) · [M9 재적재](../../backend/src/main/java/com/sfaas3/team3/alert/service/AlertMasterDataReloader.java)
- [ ] **삭제와 신규 배정 경합.** AGV 작업 상태는 OnTrack이 수신한 상태로 확인한다. 상태 확인부터 기준정보 저장까지 새 배정이 들어올 수 있으므로, 실제 FMS와 삭제 시나리오를 검증하고 배정을 막거나 삭제를 보류할 조건을 팀과 확정한다. [삭제 보호 명세 §4.1](master-data-admin.md)
- [ ] **감사 로그.** 행 추가·수정이 붙으면 해당 행위와 대상을 남긴다. 계획 발행·사용자 변경 등 다른 감사 대상은 이력에 연결할 범위와 담당자를 확인한다.
- [ ] **구간 거리표.** 현재 업로드된 거리표와 간선의 일치 여부를 검사한다. 간선·경로 변경에 따른 거리표 자동 재계산과 검증 순서를 구현하고 회귀 테스트한다.
- [ ] **계약 문서 동기화.** B안과 `/snapshot`, M8·M9 재적재, 행 삭제, 감사 로그의 확정 동작을 [관리 API 명세](master-data-admin.md)와 [인터페이스 계약](../design/interface.md)에 반영한다. 일부 설명은 A/B 결정 전 상태를 담고 있다.

## DB 리뷰 및 전환

- [ ] **버전 표 승인.** [버전 스키마 변경안](../design/master-data-version-schema.sql)을 사람이 리뷰한 뒤 `V6__create_master_data_version.sql`로 반영한다. 감사 조회·행 감사 기록에 필요한 [감사 상세 스키마 변경안](../design/master-data-audit-schema.sql)도 함께 검토하고, 버전 표 뒤에 적용한다. 승인 전 배포 기본값은 `MASTER_DATA_LOAD_TO_DB=false`이며, 메모리 반영값은 서버 재시작 시 초기화된다.
- [ ] **기존 행 테이블 전환.** `master_data_row` 변경안 철회를 확인한다. 이를 사용한 환경은 [전환 절차 §10](../design/master-data-load.md)에 따라 백업·이관·검증한 후 담당자가 기존 테이블 정리를 결정한다.
- [ ] **보관 정책.** 이전 버전 보관 개수와 정리 기준을 정한다. 버전 행은 감사 조회에도 사용하므로, 보관 정책이 감사 이력에 미치는 영향을 함께 검토한다.

## 통합 완료 확인

11/17 재검증에서 **백엔드 211개, FE 29개가 모두 통과**했다. 실패·건너뜀은 0개다.

- 백엔드는 기준정보 패키지, 경보 기준정보 로더, 서버 라우트 및 보안 설정 테스트를 실행했다. 격리 PostgreSQL에서 스키마 변경안을 사용해 재시작 후 데이터 유지, JDBC 버전 적용 계약, 삭제와 감사 이력의 커밋·롤백을 확인했다. 업로드 제한의 실제 HTTP 시험과 MQTT 발행 단위 시험도 통과했다.
- FE는 `masterAdmin.spec.js`, `AdminView.spec.js`를 실행했다. 가짜 모드와 HTTP 모의 응답 범위다. 아래 실제 서버 모드 및 브로커 연동은 후속 통합 검증에 포함한다.

- [ ] FE에서 Excel 선택 → 미리보기 → [적용] → 기준정보·배치 갱신을 실제 서버 모드로 확인한다. 잘못된 Excel, 오래된 버전, 초과 용량도 확인한다.
- [ ] 격리 PostgreSQL에 승인 대상 스키마를 적용해 재시작 후 버전·감사 이력 유지, 무변경·롤백 시 미기록을 확인한다.
- [ ] 격리 Mosquitto에서 기준정보 변경 → MQTT 알림 → FMS·시뮬레이터 REST 조회 → 새 작업에 새 버전 사용을 확인한다. OnTrack 내부 M8·M9와 FE WebSocket 갱신도 확인한다.
