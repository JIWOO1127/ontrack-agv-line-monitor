# 기준정보 JSON 변환기

팀 기준정보 시트(.xlsx)를 시트마다 JSON 파일 하나로 바꿔 `docs/design/master-data/`에 둔다.
시뮬레이터, 백엔드 시험 데이터, 3D 화면 배치가 같은 기준정보를 읽게 하려는 것이다.

## 갱신 순서

1. 기준정보 시트를 고친다(원본은 시트다. JSON을 손으로 고치지 않는다).
2. 시트를 .xlsx로 내려받는다.
3. 변환하고 시험한다.

```bash
pip install -r tools/master-data/requirements.txt
python tools/master-data/xlsx2json.py 내려받은파일.xlsx           # JSON 갱신
python tools/master-data/xlsx2json.py 내려받은파일.xlsx --check   # 바뀔 파일만 확인 (쓰지 않음)
python -m unittest discover -s tools/master-data -v                # 형식·참조 시험
```

4. 바뀐 JSON을 PR로 올린다.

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
