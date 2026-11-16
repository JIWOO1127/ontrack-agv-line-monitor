# 기준정보 관리 API (초안, T3-23 화면 · T3-24 서버)

> **초안**입니다. 화면(T3-23, 성재원)은 이 문서로 가짜 모드를 먼저 만들고, 서버(T3-24, 조성원)는 구현하면서 바뀐 곳을 이 문서에 고칩니다.
> 바꾸는 사람은 PR에 "명세 변경"이라고 적어 서로 알 수 있게 합니다.
> 조회 API는 `docs/api/master-data.md`(이미 있음), Excel 내보내기는 interface.md §4를 따릅니다.

## 1. 왜 필요한가
- 11/13 강사님 피드백: AGV·설비 추가·등록·삭제 관리 페이지가 필요하다.
- 지금 기준정보 원본은 `docs/design/master-data/*.json` 파일이다. 바꾸려면 시트 수정 → 변환 → 모든 프로그램 재시작이 필요하다.
- 기준정보는 OnTrack(M8·M9), FMS, 시뮬레이터, 화면이 모두 쓴다. 그래서 "저장"보다 **검증하고 모두에게 알리는 것**이 핵심이다.

## 2. 원칙
1. **버전 단위로 바꾼다.** 행 하나를 고쳐도 기준정보 전체의 새 버전을 만든다 → 전체 검증(`MasterDataValidator`: 참조, 중복, 값 범위) → 통과하면 적용. 실패하면 아무것도 바뀌지 않는다.
2. **화면 수정과 Excel 올리기는 같은 길**로 반영한다.
3. **적용하면 알린다**(5장). 받는 프로그램이 다시 읽는다.
4. **지우면 깨지는 것은 막는다**(4장).
5. ADMIN만 바꿀 수 있다. 모든 변경은 감사 로그에 남는다(interface.md §5 "기준정보 반영").

## 3. 엔드포인트
목록 응답은 interface.md §4의 `{"items":[...],"total":n}`. 오류는 §6 공통 형식.
행 필드 이름은 기준정보 JSON의 열 이름(snake_case) 그대로다.

| 메서드 | URL | 하는 일 | 권한 |
| --- | --- | --- | --- |
| GET | `/api/master-data/{sheet}` | 조회 (있음, `master-data.md`) | OPERATOR |
| GET | `/api/master-data/versions` | 버전 목록: `version`, `applied_at`, `applied_by`, `source`(`EDIT`/`IMPORT`/`FILE`), `summary` | ADMIN |
| POST | `/api/master-data/{sheet}/rows` | 행 추가. 본문 = 행 하나 | ADMIN |
| PATCH | `/api/master-data/{sheet}/rows/{id}` | 행 수정. 본문 = 바꿀 필드만. `{id}`는 시트의 키 열 값 | ADMIN |
| DELETE | `/api/master-data/{sheet}/rows/{id}` | 행 삭제 | ADMIN |
| POST | `/api/master-data/imports` | Excel(내보내기와 같은 16개 시트) 통째로 반영. multipart, 필드 이름 `file` | ADMIN |
| GET | `/api/master-data/export` | Excel 내보내기 (있음, #23) | ADMIN |

**이번에 행 단위 수정을 여는 시트**(나머지는 Excel 올리기로만 바꾼다):

| sheet | 키 열 (`{id}`) | 화면 탭 |
| --- | --- | --- |
| `agvs` | `agv_id` | AGV |
| `equipment` | `equip_id` | 설비 |
| `routing` | `seq` | (공정, 11/20 이후 검토) |

### 3.1 추가 `POST /api/master-data/agvs/rows`
```json
{"agv_id":"AGV-B05","agv_kind":"차체","job":"BF → 셀 → 검사 차체 이송","home_station":"ST-WAIT-B","charge_zone":"CH-B",
 "battery_low_pct":20,"battery_full_pct":80,"speed_empty_mps":1.2,"speed_loaded_mps":1.0,"max_load_kg":2000,
 "comm":"Wi-Fi, MQTT, VDA 5050","note":null}
```
성공 `201`:
```json
{"version":12,"applied_at":"2026-11-17T10:15:30+09:00","row":{"agv_id":"AGV-B05","agv_kind":"차체", "...": "..."}}
```

### 3.2 수정 `PATCH /api/master-data/equipment/rows/S2-EQ1`
```json
{"equip_name":"파티션 장착 갠트리 (2호기)","endpoint":"192.168.0.41:4840"}
```
성공 `200`: 3.1과 같은 모양(바뀐 뒤 행 전체).
키 열(`equip_id`)은 바꿀 수 없다 → `400 VALIDATION_ERROR`. 바꾸려면 새로 추가하고 옛 행을 지운다.

### 3.3 삭제 `DELETE /api/master-data/agvs/rows/AGV-B04`
성공 `200`: `{"version":13,"applied_at":"..."}`

### 3.4 검증 실패 `400 VALIDATION_ERROR`
```json
{"status":400,"code":"VALIDATION_ERROR","message":"기준정보 검증에 실패했습니다",
 "errors":[{"field":"home_station","reason":"없는 스테이션 ST-WAIT-X"},{"field":"battery_low_pct","reason":"0~100 사이여야 합니다"}],
 "ts":"2026-11-17T10:15:30+09:00"}
```
`imports`는 행 번호까지 준다: `errors[{"sheet":"agvs","row":7,"field":"agv_id","reason":"중복"}]`.

## 4. 막는 경우 `409 CONFLICT`
| 경우 | 이유 |
| --- | --- |
| 작업 중인 AGV 삭제 (AGV 상태의 `remaining_nodes > 0` 또는 FMS task 진행 중) | FMS 배차가 깨짐 |
| 다른 시트가 참조하는 설비 삭제 (스테이션 `equip_id`, 태그 `equip_id`) | 참조가 끊김. 먼저 참조하는 행을 고친다 |
| 이미 있는 키로 추가 | 중복 |
| 다른 사람이 먼저 바꿈 (`If-Match: <version>` 헤더가 현재 버전과 다름) | 덮어쓰기 방지. 화면은 다시 읽고 다시 시도 |

`409`의 `message`에 이유와 참조하는 곳을 쓴다(예: "ST-S2-N, Q-CV1 태그 3개가 S2-EQ1을 참조합니다").

## 5. 변경 알림 (서버가 정하고 계약에 추가)
적용하면 MQTT로 알린다. 아래 두 안 중 T3-24에서 정하고 interface.md §2에 토픽을 추가한다.

| 안 | 토픽 | 받는 쪽 |
| --- | --- | --- |
| A (제안) | `ontrack/v1/master-data/snapshot` retained, 본문 `{msg_id, ts, version, sheets:{...16개 시트 행...}}` | FMS·시뮬레이터가 로그인 없이 받음. 새로 켜도 retained로 바로 받음 |
| B | `ontrack/v1/master-data/changed` retained, 본문 `{msg_id, ts, version}` → REST로 가져감 | 메시지는 작지만 FMS·시뮬레이터에 인증이 필요 |

적용 시점: 받는 쪽은 진행 중인 일(FMS task 등)은 옛 값으로 끝내고, 새 일부터 새 버전을 쓴다.
화면은 `/topic/master-data`(버전만)를 받으면 기준정보를 다시 조회하고 3D를 다시 그린다.

## 6. 화면 (T3-23)
- 주소 `/admin`, 탭: 기준정보(시트 보기, Excel 내보내기·올리기, 버전 목록) · AGV · 설비 · 사용자. ADMIN만 메뉴가 보인다.
- AGV·설비 탭: 표 → 추가·수정은 옆 패널 폼(필드는 시트 열), 삭제는 확인창. 저장하면 버전 번호와 함께 "적용됨" 표시.
- 검증 오류는 필드 옆에, 409는 이유를 그대로 보여 준다.
- 선택 목록: `agv_kind`(차체/부품), `home_station`·`charge_zone`(스테이션·구역 시트), `zone_id`(구역 시트), `equip_type`(기존 값들)

## 7. 남은 결정 (T3-24에서)
- 5장 A/B
- 삭제 대신 "사용 안 함" 열을 둘지
- `routing`(공정) 행 수정을 이번에 열지 (시연 범위상 Excel 올리기만 권장)
- 기준정보 DB 표: `docs/design/master-data-schema.sql` 기반 마이그레이션(변경안 → 사람 승인, AGENTS.md §10)
