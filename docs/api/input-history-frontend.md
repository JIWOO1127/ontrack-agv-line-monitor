# T3-11·T3-8 투입 이력 프론트 구현 요청서

2026-11-16, `feat/T3-24-master-data-admin` HEAD `206a82d`의 계획·차량 조회 코드와 현재 프론트를 대조했다. “투입 이력”은 계획의 업로드·발행 기록과 차량의 실제 투입·공정 기록을 포함해 정리했다.

계획 업로드·발행 화면은 기존 [투입 계획 요청서](plans-frontend.md)를 사용한다. 이 문서는 `/history`의 차량 탭에서 제공할 실제 투입 이력·상세 연결을 요청한다. 화면 설계서에는 차량 작업지시서 목록과 상세 이력이 정의되어 있다. [OnTrack 화면 설계서 §4](https://sfaas3-team3.atlassian.net/wiki/spaces/T3/pages/4915235/OnTrack)

## 1. 현재 API와 화면 작업

| 이력 | 현재 API | 프론트 요청 |
| --- | --- | --- |
| 계획 업로드·발행 기록 | `GET /api/plans` | 기존 `/plans` 목록에서 상태·업로드일·발행일 표시 유지 |
| 실제 투입 차량 목록 | `GET /api/vehicles` | `/history` 차량 탭의 목록에 연결 |
| 차량별 투입·공정 기록 | `GET /api/vehicles/{body_no}` | 목록 행 선택 시 상세 타임라인 연결 |
| 차량 상태 변화 | `/ws`의 STOMP `/topic/vehicles` | 이력 화면에서 실시간 갱신할 경우 기존 구독·스토어 활용 |
| 서버 기간 검색·필터·페이지 조회 | 준비 중 | 현재 받은 차량 목록의 화면 필터로 처리하거나 추가 서버 계약 요청 |
| 감사 로그 | 준비 중 | 관리자 감사 로그 화면은 서버 조회 API 구현 후 연결 |

조회 API는 OPERATOR와 ADMIN이 사용할 수 있다. 차량 조회는 `ontrack.tracking.enabled=true`인 서버에서 제공된다. 시각은 시간대가 포함된 ISO-8601이며 KST로 표시한다.

`GET /api/plans`의 `RELEASED`·`released_at`은 계획 발행 결과다. 실제 차량 투입 시각은 차량 응답의 `registered_at`에서 읽는다. 계획별 실제 투입·완료 집계가 필요하면 별도 집계 계약이 필요하다.

## 2. 차량 목록·상세 응답

목록은 `{items, total}`, 상세는 차량 객체 하나다. 아래는 목록 형식의 설명용 예시다.

```json
{
  "items": [
    {
      "body_no": "PV5-261116-0003",
      "spec": "CARGO",
      "plan_id": "PLAN-261116-01",
      "plan_seq": 3,
      "status": "IN_PROGRESS",
      "registered_at": "2026-11-16T09:00:00+09:00",
      "completed_at": null,
      "current_step": "M1",
      "current_phase": "END",
      "reworked": false,
      "rework_count": 0,
      "out_of_order": false,
      "steps": [
        {
          "step_id": "M1",
          "round": 1,
          "arrived_at": "2026-11-16T09:00:10+09:00",
          "started_at": "2026-11-16T09:00:15+09:00",
          "ended_at": "2026-11-16T09:02:00+09:00",
          "result": null,
          "ng_code": null,
          "out_of_order": false
        }
      ]
    }
  ],
  "total": 1
}
```

| 필드 | 화면 표시 |
| --- | --- |
| `body_no` | 차체 번호. 목록 키·상세 요청 식별자 |
| `spec` | 기준정보 사양 이름과 연결 |
| `plan_id`, `plan_seq` | 연결된 계획과 순번. 없으면 `—` 또는 “계획 연결 없음” |
| `registered_at` | 실제 투입 시각. 없으면 `—` |
| `completed_at` | 출고 완료 시각. 없으면 `—` |
| `status` | `IN_PROGRESS` 진행 중, `DONE` 완료 |
| `current_step`, `current_phase` | 최근 기록된 공정과 단계. 값이 없으면 `—` |
| `reworked`, `rework_count` | 재작업 표시와 횟수. 횟수는 2회차 이상인 공정 기록 수 |
| `out_of_order` | 순서 이상 표시 |
| `steps` | 공정별 회차·진입·시작·완료 시각·판정·NG 사유 |

현재 목록은 서버가 보유한 차량 전체를 차체 번호 순으로 제공한다. 조회 기간·상태·계획 ID·검색어·페이지 파라미터는 구현되어 있지 않다. 화면 필터는 받은 목록에 적용한다. 차량 공정 이력은 상세 응답의 `steps`를 사용한다.

## 3. 기존 프론트 코드 재사용

| 코드 | 활용할 부분 |
| --- | --- |
| `frontend/src/api/plant.js` | `fetchVehicles()` 목록, `fetchVehicle(bodyNo)` 상세 |
| `frontend/src/api/mappers.js` | `mapVehicle()`의 서버 필드 변환·공정별 회차 묶기 |
| `frontend/src/components/cards/VehicleCard.vue` | 차량 작업지시서·재작업 회차 상세 표시 |
| `frontend/src/api/realtime.js` | 차량 STOMP 수신과 연결 관리 |
| `frontend/src/stores/plant.js` | 차량 ID별 상태 갱신과 기준정보 연결 |

서버의 `steps`는 공정·회차별 평평한 배열이다. 기존 `mapVehicle()`은 이를 공정별 `attempts`로 묶는다. 현재 정규화 모델의 투입 시각은 `createdAt`, 완료 시각은 `finishedAt`, 공정 상태는 `currentZone`·`currentPhase`에 대응한다. API 함수에서 반환하는 정규화 모델을 활용한다.

관리 화면과 같은 헤더에서 이력 메뉴를 연결하고 `/history` 라우트에 차량 목록·상세를 구성하도록 요청한다. 현재 `frontend/src/router/index.js`에는 로그인·관제·투입 계획 라우트가 있으며 이력 화면 라우트를 추가해야 한다.

## 4. 조회·갱신·오류 처리

- 진입 시 목록을 조회하고, 행 선택 시 해당 차량 상세를 조회한다. API 경로의 차체 번호는 `encodeURIComponent()`로 처리한다.
- 초기 로딩·빈 목록·조회 실패를 구분하고 재조회 버튼을 제공한다.
- 빠르게 행을 선택할 때 이전 차량의 응답이 현재 상세를 덮어쓰지 않도록 처리한다.
- `404 NOT_FOUND`는 해당 차량을 찾을 수 없다는 안내를 표시한다. 401은 기존 공통 처리로 로그인 화면에 연결한다.
- `steps: []`, `null` 시각·계획 연결, 판정 없는 공정도 표시할 수 있게 한다.
- 재작업은 같은 공정의 `round`와 NG·OK 기록을 회차별로 표시하고 순서 이상 표시를 유지한다.
- 실시간 연결을 사용할 경우 화면 갱신 빈도를 제한한다. 재연결 후에는 REST로 다시 조회한다. 실시간 구독 생명주기는 현재 관제 화면의 스토어 연결·해제 방식과 맞춘다.

## 5. 프론트 완료 확인

- [ ] 이력 메뉴·`/history` 차량 탭이 OPERATOR와 ADMIN에게 열린다.
- [ ] 차체 번호·사양·계획·실제 투입일·완료일·현재 상태를 표시한다.
- [ ] 행 선택 시 현재 서버의 차량 상세를 타임라인으로 표시한다.
- [ ] 재작업 NG→OK 회차와 `out_of_order`를 표시한다.
- [ ] 빈 목록·빈 공정·계획 연결 없음·404·401·통신 실패를 구분한다.
- [ ] 화면 검색·필터가 적용되는 데이터 범위가 서버에서 받은 목록임을 따른다.
- [ ] 계획 발행 기록은 [기존 요청서](plans-frontend.md)의 응답 필드와 상태를 사용한다.

## 6. 확인한 근거와 실행 범위

- `backend/src/main/java/com/sfaas3/team3/plan/controller/PlanController.java`
- `backend/src/main/java/com/sfaas3/team3/plan/dto/PlanResponse.java`
- `backend/src/main/java/com/sfaas3/team3/tracking/controller/TrackingQueryController.java`
- `backend/src/main/java/com/sfaas3/team3/tracking/service/TrackingQueryService.java`
- `backend/src/main/java/com/sfaas3/team3/tracking/dto/VehicleResponse.java`
- `backend/src/main/java/com/sfaas3/team3/tracking/dto/StepResponse.java`

필드별 상세는 [추적 조회 API](tracking.md)를 참고한다. 이번 문서 정리에서는 실제 차량 이벤트 투입과 서버 이력 조회를 실행하지 못함.
