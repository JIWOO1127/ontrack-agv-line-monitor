# 기준정보 JSON 변환기

기준정보 엑셀(.xlsx)을 시트마다 JSON 파일 하나로 바꿔 `docs/design/master-data/`에 둔다.
시뮬레이터, 백엔드 시험 데이터, 3D 화면 배치가 같은 기준정보를 읽게 하려는 것이다.

> **원본은 저장소 JSON(`docs/design/master-data/`)이다** (11/18 PM 결정, #3조-ontrack에 공유). 따로 관리하는 엑셀 원본은 없다.
> 엑셀은 보기·편집용으로 JSON에서 내보내 쓰고(관리 화면 [Excel 내보내기]), 엑셀로 고쳤으면 이 변환기로 JSON에 다시 반영한다.

## 갱신 순서

**JSON을 직접 고칠 때 (기본)**

1. `docs/design/master-data/<시트>.json`을 고친다.
2. 가짜 모드 복사본 `frontend/src/api/fake/master-data/<시트>.json`도 같은 내용으로 고친다(`masterData.spec.js`가 두 곳이 같은지 검사한다).
3. 시험하고 PR로 올린다. 시트별 행 수를 고정한 테스트(예: `MasterDataQueryServiceTest`)가 있으면 기대값도 맞춘다.

```bash
python -m unittest discover -s tools/master-data -v                # 형식·참조 시험
cd frontend && npx vitest run src/api/__tests__/masterData.spec.js  # 가짜 복사본 일치
```

**엑셀로 고칠 때**

1. 관리 화면 [Excel 내보내기] 또는 지금 JSON에서 만든 .xlsx를 받아 고친다.
2. 변환하고 시험한다. 변환 결과(JSON)와 가짜 복사본을 PR로 올린다.

```bash
pip install -r tools/master-data/requirements.txt
python tools/master-data/xlsx2json.py 고친파일.xlsx --check   # 바뀔 파일만 확인 (쓰지 않음)
python tools/master-data/xlsx2json.py 고친파일.xlsx           # JSON 갱신
python -m unittest discover -s tools/master-data -v
```

## 파일

| 시트 | 파일 | 시트 | 파일 |
| --- | --- | --- | --- |
| 구역 | `zones.json` | 키트 | `kits.json` |
| 스테이션 | `stations.json` | 재고 기준 | `inventory_policy.json` |
| 운반 구간 | `routes.json` | 공통 코드 | `codes.json` |
| 설비 | `equipment.json` | 운영 기준 | `settings.json` |
| 태그 | `tags.json` | 투입 계획 | `production_plan.json` |
| AGV | `agvs.json` | 노드 | `nodes.json` |
| 사양 | `specs.json` | 간선 | `edges.json` |
| 라우팅 | `routing.json` | 구간 거리표 | `route_matrix.json` |

`개요` 시트는 설명용이라 바꾸지 않는다. 모든 파일은 `{"sheet", "columns", "rows"}` 형식이고, `rows`의 키는 시트 첫 줄의 열 이름이다.

## 변환 규칙

- 정수인 숫자(`1.0`)는 정수(`1`)로, 시각은 ISO 문자열(`"09:00:00"`)로 바꾼다. 빈 칸은 `null`이다.
- 모르는 시트가 있거나 시트가 빠지면 멈춘다. 새 시트는 `xlsx2json.py`의 `SHEETS` 표에 더한다.
- 상용 제품명은 `PUBLIC_NAMES` 표대로 일반 명칭으로 바꾼다(AGENTS.md §11). 시트 원본은 그대로 둔다.

## 시험이 보는 것

- 시트마다 파일이 있고, ID가 비거나 겹치지 않는다.
- 스테이션 → 구역·노드·설비, 간선 → 노드(같은 통로망), 구간 거리표의 경로 → 실제 간선, AGV → 대기 스테이션·충전 구역, 키트·재고·투입 계획 → 사양·키트를 가리킨다.
- 사양 비율의 합이 1이다. 재고는 재주문점 ≤ 초기 ≤ 최대다.
- 시트에서 아직 정리하지 않은 칸(범위 표기 `Q1~Q3`, 설명 문장 등)은 시험 파일의 `KNOWN_GAPS`에 적어 두었다. 시트를 고치면 목록에서도 지운다. 목록에 없는 빈틈이 새로 생기면 시험이 실패한다.

## 단방향 순환로 지도 (T3-109)

`gen_loop_layout.py`는 지금 기준정보를 읽어, 차체·부품 통로망만 단방향 순환로로 바꾼 한 벌을 `docs/design/master-data-loop/`에 쓴다.
옛 폴더는 바꾸지 않는다. 배치와 교통 규칙은 [ADR-0023](../../docs/adr/0023-one-way-loop-traffic.md)에 있다.

```bash
python tools/master-data/gen_loop_layout.py               # 새 지도 쓰기
python tools/master-data/gen_loop_layout.py --check       # 저장된 파일이 생성 결과와 같은지
python tools/master-data/gen_loop_layout.py --keep-parts  # 부품 통로망만 옛 배치로
```

`test_gen_loop_layout.py`가 보는 것

- 생성 결과와 저장 파일이 같다. 기존 형식·참조 시험을 새 폴더에도 그대로 적용한다.
- 차선 간선은 모두 단방향이고, 양방향은 막다른 도크·충전·대기 곁가지뿐이다.
- 같은 통로망의 모든 스테이션끼리 갈 수 있다. 구간 거리표 경로는 간선 방향과 길이를 따르고, 다른 정차 지점을 지나지 않는다.
- 교착 불가능 조건: 실제 경로 위 가장 작은 원의 정지 가능 노드 수 > 그 통로망 AGV 대수(agvs.json).
- 같은 차선 위 정지 칸 간격 ≥ AGV 길이. 키팅대 입구는 교차로 INT-01이다.
