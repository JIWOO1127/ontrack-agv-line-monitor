# 단방향 순환로 지도 (T3-109)

`docs/design/master-data/`와 같은 형식의 기준정보 한 벌이다. 차체·부품 통로망만 단방향 순환로로 바뀌었다.
바뀐 시트는 nodes, edges, stations(좌표·노드), zones(CH-B), route_matrix, routes이고, 나머지 시트는 그대로 복사했다.

- **직접 고치지 않는다.** `python tools/master-data/gen_loop_layout.py`로 다시 만든다.
  - `--check`: 저장된 파일이 생성 결과와 같은지만 확인한다.
  - `--keep-parts`: 부품만 옛 배치로 되돌린다.
- 시험: `python -m unittest discover -s tools/master-data -v` (`test_gen_loop_layout.py`)
- 배치와 교통 규칙: [ADR-0023](../../adr/0023-one-way-loop-traffic.md). 작업 순서: [docs/plan/T3-109.md](../../plan/T3-109.md)
- 쓰는 법(폴더만 바꾼다)
  - 백엔드: `MASTER_DATA_DIR`
  - FMS: `--fms.master-data-dir`
  - 시뮬레이터: `--master-data`
  - 되돌릴 때는 옛 폴더로 바꾼다.
