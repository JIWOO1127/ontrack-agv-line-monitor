// 기준정보 시트 정의 (tools/master-data/xlsx2json.py와 같은 표). vue 없이 쓰는 순수 모듈.

// 시트 이름 → 파일 이름(키). null이면 JSON으로 만들지 않는다.
export const SHEETS = {
  개요: null,
  구역: 'zones',
  스테이션: 'stations',
  '운반 구간': 'routes',
  설비: 'equipment',
  태그: 'tags',
  AGV: 'agvs',
  사양: 'specs',
  라우팅: 'routing',
  키트: 'kits',
  '재고 기준': 'inventory_policy',
  '공통 코드': 'codes',
  '운영 기준': 'settings',
  '투입 계획': 'production_plan',
  노드: 'nodes',
  간선: 'edges',
  '구간 거리표': 'route_matrix',
}

// 파일 키 순서 (검사 순서)
export const SHEET_KEYS = Object.values(SHEETS).filter(Boolean)

// 파일 키 → 시트 이름
export const SHEET_NAME = Object.fromEntries(
  Object.entries(SHEETS)
    .filter(([, k]) => k)
    .map(([n, k]) => [k, n]),
)

// 시트에 남으면 안 되는 상용 제품명 (원문 → 일반 명칭)
export const PUBLIC_NAMES = [
  ['SMWP', '작업자 HMI'],
  ['인버터 LS SV008iG5A', '인버터'],
  ['PLC (Q03UDECPU)', 'PLC'],
]

// 통로망·AGV 종류 이름 (시트 값 → 화면 값)
export const NETWORK_OF = { 부품: 'PART', 차체: 'BODY', PART: 'PART', BODY: 'BODY' }
